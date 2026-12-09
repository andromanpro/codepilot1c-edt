"""Owned stdio Codex app-server client and subscription-only capability preflight."""

import argparse
from collections import deque
from datetime import datetime, timezone
from decimal import Decimal
import hashlib
import json
import os
from pathlib import Path
import queue
import subprocess
import sys
import threading
import time
import tomllib


DISABLED_FEATURES = (
    "shell_tool", "shell_snapshot",
    "multi_agent", "view_image", "sleep_tool", "apps", "memories", "hooks", "request_permissions_tool",
)


class ProtocolError(RuntimeError):
    pass


def write_json(path, value):
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    os.replace(temporary, path)


def json_text(value):
    """Encode protocol numbers without rounding assigned decimal arguments."""
    if isinstance(value, Decimal):
        if not value.is_finite():
            raise ProtocolError("Non-finite protocol number")
        return str(value)
    if isinstance(value, dict):
        if any(not isinstance(key, str) for key in value):
            raise ProtocolError("Protocol object keys must be strings")
        return "{" + ",".join(json.dumps(key, ensure_ascii=False) + ":" + json_text(item)
                              for key, item in value.items()) + "}"
    if isinstance(value, (list, tuple)):
        return "[" + ",".join(json_text(item) for item in value) + "]"
    return json.dumps(value, ensure_ascii=False, allow_nan=False)


class CodexAppServer:
    """One owned process with bounded stdio, retained events and cleanup evidence."""
    MAX_MESSAGE = 2 * 1024 * 1024

    def __init__(self, command, cwd, output, environment, *, record_payloads=True,
                 preserve_numbers=False, write_timeout=5, close_timeout=15):
        import psutil
        self.output = Path(output)
        self.output.mkdir(parents=True, exist_ok=False)
        self.stderr = (self.output / "stderr.log").open("wb")
        self.protocol = (self.output / "server.ndjson").open("wb")
        self.outbound = (self.output / "client.ndjson").open("wb")
        self.inbox = queue.Queue(maxsize=256)
        self.outgoing = queue.Queue(maxsize=16)
        self.sequence = 0
        self.notifications_seen = 0
        self.events = deque()
        self.reader_error = None
        self.record_payloads = record_payloads
        self.preserve_numbers = preserve_numbers
        self.write_timeout = write_timeout
        self.close_timeout = close_timeout
        self.admission = threading.Lock()
        self.close_lock = threading.Lock()
        self.fatal = None
        self.closing = False
        self.forced = False
        self.closed_result = None
        self.descendants = {}
        self.descendant_lock = threading.Lock()
        self.tracking_unverified = False
        self.tracker_stop = threading.Event()
        self.retained_bytes = {"server": 0, "client": 0, "stderr": 0}
        flags = subprocess.CREATE_NO_WINDOW | subprocess.BELOW_NORMAL_PRIORITY_CLASS if os.name == "nt" else 0
        try:
            self.process = subprocess.Popen(command, cwd=cwd, env=environment, stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE, stderr=subprocess.PIPE, creationflags=flags)
            self.process_birth = psutil.Process(self.process.pid).create_time()
        except BaseException:
            if hasattr(self, "process") and self.process.poll() is None:
                self.process.kill()
                self.process.wait(timeout=5)
            for file in (self.stderr, self.protocol, self.outbound):
                file.close()
            raise
        self.writer = threading.Thread(target=self._write, daemon=True)
        self.reader = threading.Thread(target=self._read, daemon=True)
        self.errors = threading.Thread(target=self._read_errors, daemon=True)
        self.tracker = threading.Thread(target=self._track, daemon=True)
        for thread in (self.writer, self.reader, self.errors, self.tracker):
            thread.start()

    def _retain(self, stream, channel, raw, message=None):
        if self.record_payloads:
            saved = raw
        else:
            saved = (json.dumps({"bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest()}) + "\n").encode("ascii")
        limit = 4 * 1024 * 1024 if channel == "stderr" else 16 * 1024 * 1024
        if self.retained_bytes[channel] + len(saved) > limit:
            if channel == "stderr":
                return
            raise ProtocolError("Codex retained protocol limit exceeded")
        stream.write(saved)
        stream.flush()
        self.retained_bytes[channel] += len(saved)

    def _abort(self, message):
        with self.admission:
            if self.fatal is None:
                self.fatal = message
        self.forced = True
        try:
            self._capture_descendants()
        except Exception:
            pass
        try:
            self._stop_descendants(force=True)
        except Exception:
            pass
        if self.process.poll() is None:
            try:
                self.process.kill()
            except OSError:
                pass

    def _read(self):
        try:
            while True:
                line = self.process.stdout.readline(self.MAX_MESSAGE + 1)
                if not line:
                    break
                if len(line) > self.MAX_MESSAGE:
                    raise ProtocolError("Codex protocol message exceeds the accepted size")
                self._retain(self.protocol, "server", line)
                value = json.loads(line, parse_float=Decimal if self.preserve_numbers else float)
                if not isinstance(value, dict):
                    raise ProtocolError("Codex protocol object required")
                self.inbox.put_nowait(value)
        except Exception as failure:
            self.reader_error = type(failure).__name__
            self._abort("Codex event queue overflow" if isinstance(failure, queue.Full)
                        else "Codex output stream failed")
        finally:
            try:
                self.inbox.put_nowait(None)
            except queue.Full:
                pass

    def _read_errors(self):
        try:
            while True:
                data = self.process.stderr.readline(self.MAX_MESSAGE + 1)
                if not data:
                    break
                self._retain(self.stderr, "stderr", data)
        except Exception:
            if not self.closing:
                self._abort("Codex stderr reader failed")

    def _write(self):
        try:
            while True:
                item = self.outgoing.get()
                if item is None:
                    break
                payload, done, result = item
                try:
                    self._retain(self.outbound, "client", payload)
                    self.process.stdin.write(payload)
                    self.process.stdin.flush()
                except Exception:
                    result.append("Codex input stream failed")
                    self._abort(result[0])
                    return
                finally:
                    done.set()
        finally:
            try:
                self.process.stdin.close()
            except (OSError, ValueError):
                pass

    def _capture_descendants(self):
        import psutil
        try:
            owner = psutil.Process(self.process.pid)
            if owner.create_time() != self.process_birth:
                return
            children = owner.children(recursive=True)
            with self.descendant_lock:
                for child in children:
                    if len(self.descendants) >= 256 and child.pid not in self.descendants:
                        self.tracking_unverified = True
                        raise ProtocolError("Owned Codex descendant bound exceeded")
                    try:
                        self.descendants[child.pid] = child.create_time()
                    except psutil.NoSuchProcess:
                        pass
        except psutil.NoSuchProcess:
            pass
        except psutil.AccessDenied:
            self.tracking_unverified = True

    def _track(self):
        while not self.tracker_stop.wait(0.1):
            try:
                self._capture_descendants()
            except Exception:
                self._abort("Codex process tracking failed")
                return

    def _owned_descendants(self):
        import psutil
        result = []
        with self.descendant_lock:
            identities = dict(self.descendants)
        for pid, started in identities.items():
            try:
                process = psutil.Process(pid)
                if process.create_time() == started and process.is_running():
                    result.append(process)
            except psutil.NoSuchProcess:
                pass
            except psutil.AccessDenied:
                self.tracking_unverified = True
        return result

    def _stop_descendants(self, force=False):
        import psutil
        for child in self._owned_descendants():
            try:
                child.kill() if force else child.terminate()
            except psutil.NoSuchProcess:
                pass
            except psutil.AccessDenied:
                self.tracking_unverified = True

    def send(self, message, timeout=None):
        payload = (json_text(message) + "\n").encode("utf-8")
        if len(payload) > self.MAX_MESSAGE:
            raise ProtocolError("Codex outbound message exceeds the accepted size")
        done, result = threading.Event(), []
        with self.admission:
            if self.fatal or self.closing or self.process.poll() is not None:
                raise ProtocolError(self.fatal or "Codex app-server input is closed")
            try:
                self.outgoing.put_nowait((payload, done, result))
            except queue.Full:
                raise ProtocolError("Codex outgoing queue overflow") from None
        if not done.wait(self.write_timeout if timeout is None else timeout):
            self._abort("Codex stdin write deadline elapsed")
            raise TimeoutError("Codex stdin write deadline elapsed")
        if result:
            raise ProtocolError(result[0])

    def receive(self, timeout):
        if self.fatal:
            raise ProtocolError(self.fatal)
        try:
            message = self.inbox.get(timeout=timeout)
        except queue.Empty:
            raise TimeoutError("Codex app-server response deadline elapsed") from None
        if message is None:
            raise ProtocolError("Codex app-server stream closed" + (" (" + self.reader_error + ")" if self.reader_error else ""))
        return message

    def request(self, method, params, timeout=30, *, allow_server_requests=False, check=None):
        self.sequence += 1
        identity = self.sequence
        self.send({"method": method, "params": params, "id": identity}, timeout=min(timeout, self.write_timeout))
        deadline = time.monotonic() + timeout
        while True:
            if check is not None:
                check()
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError("Codex app-server response deadline elapsed")
            try:
                message = self.receive(min(0.1, remaining) if check is not None else remaining)
            except TimeoutError:
                if check is not None:
                    continue
                raise
            if "method" in message:
                if "id" in message and not allow_server_requests:
                    raise ProtocolError("Unexpected Codex server request")
                if len(self.events) >= 256:
                    self._abort("Codex deferred event queue overflow")
                    raise ProtocolError("Codex deferred event queue overflow")
                self.notifications_seen += 1
                self.events.append(message)
                continue
            if message.get("id") != identity:
                raise ProtocolError("Codex app-server response identity mismatch")
            if "error" in message:
                raise ProtocolError("Codex app-server request failed for " + method + "; inspect the private protocol log")
            if not isinstance(message.get("result"), dict):
                raise ProtocolError("Codex app-server response has no result")
            return message["result"]

    def next_event(self, timeout):
        return self.events.popleft() if self.events else self.receive(timeout)

    def close(self):
        with self.close_lock:
            return self._close()

    def _close(self):
        import psutil
        if self.closed_result is not None:
            return self.closed_result
        try:
            self._capture_descendants()
        except Exception:
            self.tracking_unverified = True
            self._abort("Codex process tracking failed at close")
        with self.admission:
            self.closing = True
            try:
                self.outgoing.put_nowait(None)
            except queue.Full:
                self.forced = True
        try:
            self.process.wait(timeout=self.close_timeout)
        except subprocess.TimeoutExpired:
            self.forced = True
            try:
                self._capture_descendants()
            except Exception:
                self.tracking_unverified = True
            self._stop_descendants()
            if self.process.poll() is None:
                self.process.terminate()
            try:
                self.process.wait(timeout=3)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait(timeout=3)
        # Release queued senders even when a full queue prevented the EOF marker.
        while True:
            try:
                item = self.outgoing.get_nowait()
            except queue.Empty:
                break
            if item is not None:
                _, done, result = item
                result.append("Codex app-server input is closed")
                done.set()
        if self.writer.is_alive():
            self.outgoing.put_nowait(None)
        children = self._owned_descendants()
        _, remaining = psutil.wait_procs(children, timeout=1)
        if remaining:
            self.forced = True
            self._stop_descendants()
            _, remaining = psutil.wait_procs(remaining, timeout=2)
        if remaining:
            self._stop_descendants(force=True)
            _, remaining = psutil.wait_procs(remaining, timeout=2)
        self.tracker_stop.set()
        for thread in (self.writer, self.reader, self.errors, self.tracker):
            thread.join(timeout=2)
        if not self.reader.is_alive():
            self.process.stdout.close()
            self.protocol.close()
        if not self.errors.is_alive():
            self.process.stderr.close()
            self.stderr.close()
        if not self.writer.is_alive():
            self.outbound.close()
        self.closed_result = {"pid": self.process.pid, "process_started_at": self.process_birth,
                "exit_code": self.process.returncode, "forced": self.forced,
                "reader_stopped": not self.reader.is_alive(), "writer_stopped": not self.writer.is_alive(),
                "stderr_stopped": not self.errors.is_alive(), "tracker_stopped": not self.tracker.is_alive(),
                "process_tracking_verified": not self.tracking_unverified,
                "remaining_child_pids": [child.pid for child in remaining]}
        return self.closed_result


def dynamic_tool_probe(client, cwd, model):
    thread = client.request("thread/start", {"model": model, "cwd": str(cwd), "ephemeral": True, "allowProviderModelFallback": False,
        "approvalPolicy": "never", "sandbox": "read-only", "baseInstructions": "You are a bounded synthetic tool executor.",
        "developerInstructions": "Use only the provided probe_echo tool. Perform no other actions.",
        "dynamicTools": [{"type": "function", "name": "probe_echo", "description": "Echo one synthetic value supplied by the test.",
                          "inputSchema": {"type": "object", "properties": {"message": {"type": "string"}},
                                          "required": ["message"], "additionalProperties": False}}]})
    identity = thread["thread"]["id"]
    servers = client.request("mcpServerStatus/list", {"threadId": identity, "detail": "toolsAndAuthOnly", "limit": 100})
    if any(server.get("runtimeStatus") != "disabled" or server.get("tools") for server in servers["data"]) \
            or servers.get("nextCursor"):
        raise ProtocolError("An inherited MCP server remains in the bounded Codex thread")
    phases = []
    for cancel in [False, True]:
        text = "In this new turn, use probe_echo exactly once with message owned-fixture. After its result, answer with that returned value."
        turn = client.request("turn/start", {"threadId": identity, "model": model, "effort": "low",
                    "input": [{"type": "text", "text": text}]})["turn"]
        phase = {"turn_id": turn["id"], "cancel_requested": cancel, "dynamic_calls": 0, "final_messages": []}
        deadline = time.monotonic() + 120
        completed = acknowledged = False
        while not completed or cancel and not acknowledged:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError("Codex synthetic turn deadline elapsed")
            message = client.next_event(remaining)
            if "method" not in message:
                if message.get("id") == "owned-interrupt" and "result" in message:
                    acknowledged = True
                elif "error" in message:
                    raise ProtocolError("Codex synthetic control request failed")
                continue
            params = message.get("params", {})
            if message["method"] == "hook/started" or (message["method"] == "mcpServer/startupStatus/updated"
                    and params.get("status") == "starting"):
                raise ProtocolError("An inherited hook or MCP server started in the bounded Codex thread")
            if message["method"] == "item/tool/call":
                if params["tool"] != "probe_echo" or params["arguments"] != {"message": "owned-fixture"}:
                    raise ProtocolError("Codex requested a tool or arguments outside the synthetic contract")
                phase["dynamic_calls"] += 1
                if phase["dynamic_calls"] != 1:
                    raise ProtocolError("Codex repeated the single assigned synthetic tool")
                if cancel:
                    client.send({"method": "turn/interrupt", "id": "owned-interrupt",
                                 "params": {"threadId": identity, "turnId": turn["id"]}})
                client.send({"id": message["id"], "result": {"success": not cancel, "contentItems": [
                    {"type": "inputText", "text": "owned-fixture" if not cancel else "Tool cancelled by its owner"}]}})
            elif message["method"] == "item/started":
                item_type = params.get("item", {}).get("type")
                if item_type not in {"userMessage", "agentMessage", "reasoning", "dynamicToolCall", "plan"}:
                    raise ProtocolError("Unexpected Codex item type in the bounded probe " + str(item_type))
            elif message["method"] == "item/completed" and params.get("item", {}).get("type") == "agentMessage":
                phase["final_messages"].append(params["item"].get("text", ""))
            elif message["method"] == "thread/tokenUsage/updated" and params.get("turnId") == turn["id"]:
                phase["token_usage"] = params.get("tokenUsage")
            elif message["method"] == "turn/completed" and params.get("turn", {}).get("id") == turn["id"]:
                phase["status"] = params["turn"]["status"]
                phase["error"] = params["turn"].get("error")
                completed = True
            elif "id" in message:
                raise ProtocolError("Unexpected Codex server request in the bounded probe")
        expected = "interrupted" if cancel else "completed"
        if phase["status"] != expected or phase["dynamic_calls"] != 1:
            raise ProtocolError("Codex synthetic turn did not reach its expected state")
        if not cancel and not any("owned-fixture" in text for text in phase["final_messages"]):
            raise ProtocolError("Codex did not return the actual synthetic tool result")
        phases.append(phase)
    return {"status": "passed", "ephemeral_thread": True, "thread_id": identity,
            "inherited_mcp_tools": 0, "disabled_mcp_servers_verified": len(servers["data"]), "phases": phases}


def catalog_tool_probe(client, cwd, model, catalog, output):
    from jsonschema import Draft202012Validator
    from provider_preflight import catalog_batches, catalog_probe_prompt

    digest, batches = catalog_batches(catalog)
    report = output / "tool-catalog.json"
    result = {"status": "running", "catalog_sha256": digest, "batches": []}
    for index, (name, expected, definitions) in enumerate(batches, 1):
        row = {"requested_tool": name, "tool_count": len(definitions), "status": "registering"}
        result["batches"].append(row)
        write_json(report, result)
        thread = client.request("thread/start", {"model": model, "cwd": str(cwd), "ephemeral": True,
            "allowProviderModelFallback": False, "approvalPolicy": "never", "sandbox": "read-only",
            "baseInstructions": "You are a bounded synthetic schema executor.",
            "developerInstructions": "Use only the specifically requested dynamic function and no commands.",
            "dynamicTools": [{"type": "function", "name": item["name"], "description": item["description"],
                              "inputSchema": item["parameters"]} for item in (tool["function"] for tool in definitions)]})
        identity = thread["thread"]["id"]
        servers = client.request("mcpServerStatus/list", {"threadId": identity, "detail": "toolsAndAuthOnly", "limit": 100})
        if servers.get("nextCursor") or any(server.get("runtimeStatus") != "disabled" or server.get("tools")
                                           for server in servers["data"]):
            raise ProtocolError("An inherited MCP server remains in the schema probe")
        turn = client.request("turn/start", {"threadId": identity, "model": model, "effort": "low", "input": [
            {"type": "text", "text": catalog_probe_prompt(name, expected)}]})["turn"]
        row.update(status="running", thread_id=identity, turn_id=turn["id"])
        write_json(report, result)
        interrupt_id = f"catalog-interrupt-{index}"
        deadline = time.monotonic() + 120
        completed = interrupted = False
        while not completed or not interrupted:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise TimeoutError("Codex schema probe deadline elapsed")
            message = client.next_event(remaining)
            method = message.get("method")
            params = message.get("params", {})
            if method == "hook/started" or (method == "mcpServer/startupStatus/updated"
                                             and params.get("status") == "starting"):
                raise ProtocolError("An inherited hook or MCP server started in the schema probe")
            if method == "item/tool/call":
                if "arguments" in row or params.get("tool") != name:
                    raise ProtocolError("Codex did not request the single designated schema probe")
                arguments = params["arguments"]
                Draft202012Validator(definitions[0]["function"]["parameters"]).validate(arguments)
                if arguments != expected:
                    raise ProtocolError("Codex changed the known synthetic arguments")
                row["arguments"] = arguments
                write_json(report, result)
                client.send({"method": "turn/interrupt", "id": interrupt_id,
                             "params": {"threadId": identity, "turnId": turn["id"]}})
                client.send({"id": message["id"], "result": {"success": False, "contentItems": [
                    {"type": "inputText", "text": "Schema probe recorded; no tool was dispatched."}]}})
            elif method == "item/started":
                item_type = params.get("item", {}).get("type")
                if item_type not in {"userMessage", "agentMessage", "reasoning", "dynamicToolCall", "plan"}:
                    raise ProtocolError("An unexpected item started in the schema probe: " + str(item_type))
            elif method == "thread/tokenUsage/updated" and params.get("turnId") == turn["id"]:
                row["token_usage"] = params.get("tokenUsage")
            elif method == "turn/completed" and params.get("turn", {}).get("id") == turn["id"]:
                row.update(turn_status=params["turn"]["status"], error=params["turn"].get("error"))
                write_json(report, result)
                if "arguments" not in row or row["turn_status"] != "interrupted":
                    raise ProtocolError("Codex ended the schema probe before a verified call and controlled interruption")
                completed = True
            elif "error" in message:
                raise ProtocolError("Codex schema probe control request failed")
            elif message.get("id") == interrupt_id and "result" in message:
                interrupted = True
            elif method is not None and "id" in message:
                raise ProtocolError("Unexpected Codex server request in the schema probe")
        row["status"] = "passed"
        write_json(report, result)
    result["status"] = "passed"
    write_json(report, result)
    return result


def observe_connections(pid, stopped, observations):
    import psutil
    process = psutil.Process(pid)
    seen = set()
    while not stopped.wait(0.1):
        try:
            for connection in process.net_connections(kind="tcp"):
                if connection.raddr:
                    identity = (connection.raddr.ip, connection.raddr.port)
                    if identity not in seen:
                        seen.add(identity)
                        observations.append({"pid": pid, "remote_address": identity[0], "remote_port": identity[1],
                                             "observed_unix_s": time.time()})
        except (psutil.NoSuchProcess, psutil.AccessDenied):
            break


def preflight(executable, cwd, output, proxy_uri, model, *, probe=False, tool_catalog=None):
    if proxy_uri != "http://127.0.0.1:10809":
        raise ValueError("Use the task's explicitly selected local system proxy")
    environment = {**os.environ, "HTTP_PROXY": proxy_uri, "HTTPS_PROXY": proxy_uri, "ALL_PROXY": proxy_uri,
                   "http_proxy": proxy_uri, "https_proxy": proxy_uri, "all_proxy": proxy_uri,
                   "NO_PROXY": "127.0.0.1,localhost", "no_proxy": "127.0.0.1,localhost"}
    overrides = {"model_provider": '"openai"', "features.plugins": "false", "features.code_mode_host": "true",
                 "skills.include_instructions": "false", "skills.bundled.enabled": "false",
                 "web_search": '"disabled"', "project_doc_max_bytes": "0", "mcp_servers": "{}"}
    overrides.update({"features." + name: "false" for name in DISABLED_FEATURES})
    command = [str(executable), "app-server", "--stdio", "--strict-config"]
    codex_home = Path(environment.get("CODEX_HOME", str(Path.home() / ".codex")))
    config_file = codex_home / "config.toml"
    configured = tomllib.loads(config_file.read_text(encoding="utf-8")) if config_file.exists() else {}
    disabled_servers = sorted(configured.get("mcp_servers", {}))
    overrides["mcp_servers"] = "{" + ", ".join(json.dumps(name) + " = {enabled=false}" for name in disabled_servers) + "}"
    for key, value in overrides.items():
        command.extend(["-c", key + "=" + value])
    client = CodexAppServer(command, cwd, output, environment)
    result = {"status": "starting", "captured_utc": datetime.now(timezone.utc).isoformat(),
              "model_requested": model, "network_route": "system-proxy", "proxy_uri": proxy_uri,
              "executable": str(executable), "executable_sha256": hashlib.sha256(executable.read_bytes()).hexdigest(),
              "disabled_inherited_mcp_servers": disabled_servers,
              "scope": "Initialize, account/read without forced refresh, model/list and feature metadata; no model inference"}
    stopped = threading.Event()
    observations = []
    observer = None
    try:
        snapshot = Path(__file__).read_bytes()
        (output / "launcher-snapshot.py").write_bytes(snapshot)
        result["launcher_sha256"] = hashlib.sha256(snapshot).hexdigest()
        write_json(output / "result.json", result)
        result["initialization"] = client.request("initialize", {
            "clientInfo": {"name": "edt_worker_validation", "title": "EDT worker validation", "version": "0.1.0"},
            "capabilities": {"experimentalApi": True}})
        client.send({"method": "initialized", "params": {}})
        account = client.request("account/read", {"refreshToken": False})
        if not account.get("account") or account["account"].get("type") != "chatgpt":
            raise ProtocolError("Existing ChatGPT subscription authentication is required")
        result["authentication"] = {"type": account["account"]["type"], "plan_type": account["account"].get("planType")}
        models = []
        cursor = None
        while True:
            page = client.request("model/list", {"limit": 100, "includeHidden": False, "cursor": cursor})
            models.extend(page["data"])
            cursor = page.get("nextCursor")
            if cursor is None:
                break
        selected = [item for item in models if item.get("model") == model or item.get("id") == model]
        if len(selected) != 1:
            raise ProtocolError("Requested subscription model is unavailable or ambiguous")
        result["selected_model"] = {key: selected[0].get(key) for key in
                ["id", "model", "defaultReasoningEffort", "supportedReasoningEfforts", "inputModalities"]}
        features = client.request("experimentalFeature/list", {"limit": 100})
        result["features"] = [{key: item.get(key) for key in ["name", "enabled", "stage"]}
                               for item in features.get("data", [])]
        if probe or tool_catalog is not None:
            effective = {item["name"]: item["enabled"] for item in result["features"]}
            if any(effective.get(name) is not False for name in DISABLED_FEATURES) \
                    or effective.get("code_mode_host") is not True:
                raise ProtocolError("The bounded Codex feature policy is not fully verified")
            result["disabled_features_verified"] = list(DISABLED_FEATURES)
            result["dynamic_tool_probe_attempted"] = True
            write_json(output / "result.json", result)
            observer = threading.Thread(target=observe_connections, args=(client.process.pid, stopped, observations))
            observer.start()
            if tool_catalog is None:
                result["dynamic_tool_probe"] = dynamic_tool_probe(client, cwd, model)
                result["scope"] = "Existing subscription, experimental dynamic-tool invocation and interrupted synthetic turn"
            else:
                result["tool_compatibility"] = catalog_tool_probe(client, cwd, model, tool_catalog, output)
                result["scope"] = "Existing subscription, exact legacy schemas and two interrupted synthetic tool probes"
            if not any(item["remote_address"] == "127.0.0.1" and item["remote_port"] == 10809 for item in observations):
                raise ProtocolError("The model probe has no observed connection to the selected proxy")
            if any(item["remote_address"] not in {"127.0.0.1", "::1"} for item in observations):
                raise ProtocolError("The model probe has an observed non-loopback connection")
        result["status"] = "passed"
    except Exception as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
    finally:
        stopped.set()
        if observer is not None:
            observer.join()
        result["network_observations"] = observations
        result["cleanup"] = client.close()
        if (result["cleanup"]["forced"] or result["cleanup"]["exit_code"] != 0
                or not result["cleanup"]["reader_stopped"] or result["cleanup"].get("remaining_child_pids")):
            result["status"] = "failed"
        inferred = result.get("dynamic_tool_probe_attempted", False)
        result["model_requests"] = None if inferred else 0
        result["model_requests_status"] = "app_server_turns_observed" if inferred else "no_inference"
        write_json(output / "result.json", result)
    return result


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--executable", type=Path, required=True)
    parser.add_argument("--cwd", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--proxy-uri", required=True)
    parser.add_argument("--model", required=True)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--probe-dynamic-tools", action="store_true")
    modes.add_argument("--tool-catalog", type=Path, help="Register a captured catalog in two bounded subscription turns")
    args = parser.parse_args()
    result = preflight(args.executable.resolve(strict=True), args.cwd.resolve(strict=True),
                       args.output.resolve(), args.proxy_uri, args.model, probe=args.probe_dynamic_tools,
                       tool_catalog=args.tool_catalog)
    print(json.dumps({key: result[key] for key in ["status", "model_requested", "model_requests", "network_route"]}))
    raise SystemExit(0 if result["status"] == "passed" else 1)

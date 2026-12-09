"""Job-scoped subscription Codex controller for the external worker facade."""

import argparse
from collections import deque
from decimal import Decimal
import hashlib
import http.client
import ipaddress
import json
import os
from pathlib import Path
import queue
import re
import signal
import socket
import sys
import threading
import time
from urllib.parse import urlsplit
import uuid

from codex_appserver import CodexAppServer, DISABLED_FEATURES, ProtocolError, json_text


PROTOCOL = "2025-11-25"
WIRE_LIMIT = 16 * 1024 * 1024
CONFIG_FEATURES = ("remote_plugin", "auth_elicitation", "tool_suggest")
ITEM_TYPES = {"userMessage", "agentMessage", "reasoning", "dynamicToolCall", "plan"}
IDENTIFIER = re.compile(r"[A-Za-z0-9_.-]{1,120}\Z")
DIGEST = re.compile(r"[0-9a-f]{64}\Z")


class ControllerFailure(ProtocolError):
    def __init__(self, code):
        self.code = code
        super().__init__(code)


class ServiceFailure(ControllerFailure):
    pass


class TransportUncertain(ControllerFailure):
    pass


class ParentInputWatch:
    """Observe owner-pipe EOF without consuming a separate control protocol."""
    def __init__(self, descriptor, cancellation):
        self.descriptor = descriptor
        self.cancellation = cancellation
        self.stop = threading.Event()
        self.failed = False
        self.thread = threading.Thread(target=self._watch, daemon=True, name="external-worker-owner-input")

    def start(self):
        self.thread.start()

    def _watch(self):
        try:
            if os.name == "nt":
                import ctypes
                from ctypes import wintypes
                import msvcrt
                kernel = ctypes.WinDLL("kernel32", use_last_error=True)
                peek = kernel.PeekNamedPipe
                peek.argtypes = [wintypes.HANDLE, wintypes.LPVOID, wintypes.DWORD,
                                 ctypes.POINTER(wintypes.DWORD), ctypes.POINTER(wintypes.DWORD),
                                 ctypes.POINTER(wintypes.DWORD)]
                peek.restype = wintypes.BOOL
                handle = msvcrt.get_osfhandle(self.descriptor)
                while not self.stop.wait(0.05):
                    available = wintypes.DWORD()
                    if not peek(handle, None, 0, None, ctypes.byref(available), None):
                        if ctypes.get_last_error() not in {109, 232, 233}:
                            self.failed = True
                        self.cancellation.set()
                        return
                    if available.value:
                        os.read(self.descriptor, 1)
                        self.cancellation.set()
                        return
            else:
                import select
                while not self.stop.wait(0.05):
                    ready, _, _ = select.select([self.descriptor], [], [], 0)
                    if ready:
                        os.read(self.descriptor, 1)
                        self.cancellation.set()
                        return
        except Exception:
            self.failed = True
            self.cancellation.set()

    def close(self):
        self.stop.set()
        self.thread.join(timeout=1)
        require(not self.thread.is_alive(), "PARENT_INPUT_WATCH_UNSETTLED")
        require(not self.failed, "PARENT_INPUT_UNAVAILABLE")


def require(condition, code):
    if not condition:
        raise ControllerFailure(code)


def digest(text):
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def strict_json(text):
    def pairs(values):
        result = {}
        for key, value in values:
            require(key not in result, "DUPLICATE_JSON_KEY")
            result[key] = value
        return result

    def invalid_constant(value):
        raise ControllerFailure("NONFINITE_JSON_NUMBER")

    try:
        return json.loads(text, parse_float=Decimal, object_pairs_hook=pairs, parse_constant=invalid_constant)
    except (ValueError, UnicodeError, RecursionError):
        raise ControllerFailure("INVALID_JSON") from None


def canonical_request_hash(dispatch):
    """Match WorkerService's recursively sorted Gson JSON for a saved claim."""
    def ordered(value):
        if isinstance(value, dict):
            keys = sorted(value, key=lambda key: key.encode("utf-16-be"))
            return {key: ordered(value[key]) for key in keys if value[key] is not None}
        if isinstance(value, list):
            return [ordered(item) for item in value]
        return value

    claim = {key: value for key, value in dispatch.items() if key not in {"protocol_version", "action"}}
    text = json_text(ordered(claim))
    for character in ("<", ">", "&", "=", "'", "\u2028", "\u2029"):
        text = text.replace(character, "\\u" + format(ord(character), "04x"))
    return digest(text)


def safe_text(value, capability):
    require(isinstance(value, str), "TEXT_REQUIRED")
    require(capability not in value, "CAPABILITY_IN_MODEL_TEXT")
    # Lone UTF-16 surrogates have no UTF-8 wire representation.
    try:
        value.encode("utf-8")
    except UnicodeError:
        raise ControllerFailure("INVALID_TEXT_ENCODING") from None
    return value


def atomic_json(path, value):
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json_text(value) + "\n", encoding="utf-8")
    os.replace(temporary, path)


class Bootstrap:
    def __init__(self, value, script_path, *, now_ms=None):
        require(isinstance(value, dict), "INVALID_BOOTSTRAP")
        self.value = value
        require(type(value.get("schema_version")) is int and value["schema_version"] == 1
                and type(value.get("protocol_version")) is int and value["protocol_version"] == 1,
                "UNSUPPORTED_BOOTSTRAP_VERSION")
        for key in ("job_id", "lease_id"):
            try:
                require(isinstance(value.get(key), str) and str(uuid.UUID(value[key])) == value[key],
                        "INVALID_BOOTSTRAP_IDENTITY")
            except (ValueError, AttributeError):
                raise ControllerFailure("INVALID_BOOTSTRAP_IDENTITY") from None
        for key in ("capability", "specification_sha256", "catalog_sha256"):
            require(isinstance(value.get(key), str) and DIGEST.fullmatch(value[key]), "INVALID_BOOTSTRAP_DIGEST")
        self.capability = value["capability"]
        require(type(value.get("attempt")) is int and value["attempt"] >= 1, "INVALID_ATTEMPT")
        require(type(value.get("max_steps")) is int and 1 <= value["max_steps"] <= 100, "INVALID_STEP_BOUND")
        require(type(value.get("timeout_ms")) is int and 100 <= value["timeout_ms"] <= 3_600_000,
                "INVALID_TIMEOUT_BOUND")
        require(type(value.get("deadline_epoch_ms")) is int, "INVALID_DEADLINE")
        remaining = value["deadline_epoch_ms"] - (time.time_ns() // 1_000_000 if now_ms is None else now_ms)
        require(remaining > 0, "TIMED_OUT")
        self.deadline = time.monotonic() + min(remaining, value["timeout_ms"]) / 1000
        self.endpoint = urlsplit(value.get("endpoint", ""))
        try:
            host = self.endpoint.hostname
            is_loopback = host == "localhost" or ipaddress.ip_address(host).is_loopback
            port = self.endpoint.port
        except (ValueError, TypeError):
            raise ControllerFailure("INVALID_WORKER_ENDPOINT") from None
        require(self.endpoint.scheme == "http" and is_loopback and port is not None and 1 <= port <= 65535
                and self.endpoint.username is None and self.endpoint.password is None
                and not self.endpoint.query and not self.endpoint.fragment
                and self.endpoint.path == "/worker/" + value["job_id"] + "/" + value["lease_id"] + "/mcp",
                "INVALID_WORKER_ENDPOINT")
        self.controller = value.get("controller")
        require(isinstance(self.controller, dict) and self.controller.get("kind") == "codex-app-server",
                "INVALID_CONTROLLER_PROFILE")
        for key in ("controller_sha256", "profile_manifest_sha256"):
            require(isinstance(self.controller.get(key), str) and DIGEST.fullmatch(self.controller[key]),
                    "INVALID_CONTROLLER_DIGEST")
        require(hashlib.sha256(Path(script_path).read_bytes()).hexdigest() == self.controller["controller_sha256"],
                "CONTROLLER_HASH_MISMATCH")
        for key in ("codex_executable", "codex_home", "working_directory", "output_directory"):
            text = safe_text(self.controller.get(key), self.capability)
            path = Path(text)
            require(path.is_absolute(), "ABSOLUTE_PROFILE_PATH_REQUIRED")
            self.controller[key] = str(path.resolve())
        require(Path(self.controller["codex_executable"]).is_file(), "CODEX_EXECUTABLE_UNAVAILABLE")
        for key in ("codex_home", "working_directory"):
            require(Path(self.controller[key]).is_dir(), "PROFILE_DIRECTORY_UNAVAILABLE")
        self.output = Path(self.controller["output_directory"])
        working = Path(self.controller["working_directory"])
        require(self.output != working and self.output.is_relative_to(working), "INVALID_OUTPUT_DIRECTORY")
        for key in ("model", "reasoning_effort"):
            text = safe_text(self.controller.get(key), self.capability)
            require(0 < len(text) <= 120 and not any(ord(character) < 32 for character in text), "INVALID_MODEL_PROFILE")
        require(self.controller.get("network_route") == "system-proxy", "UNSUPPORTED_NETWORK_ROUTE")
        proxy = urlsplit(safe_text(self.controller.get("proxy_uri"), self.capability))
        try:
            require(proxy.scheme in {"http", "https", "socks5", "socks5h"} and proxy.hostname and proxy.port
                    and proxy.username is None and proxy.password is None and not proxy.query and not proxy.fragment
                    and proxy.path in {"", "/"}, "INVALID_PROXY_PROFILE")
        except ValueError:
            raise ControllerFailure("INVALID_PROXY_PROFILE") from None

    @classmethod
    def read(cls, path, script_path):
        path = Path(path)
        require(path.is_absolute() and path.is_file() and not path.is_symlink(), "INVALID_BOOTSTRAP_FILE")
        require(path.stat().st_size <= 1024 * 1024, "BOOTSTRAP_TOO_LARGE")
        if os.name != "nt":
            require(path.stat().st_mode & 0o077 == 0, "BOOTSTRAP_PERMISSIONS")
        return cls(strict_json(path.read_text(encoding="utf-8")), script_path)

    def remaining(self):
        return self.deadline - time.monotonic()


class ScopedMcpClient:
    """POST-only transport with a lease-local bearer and session, without proxy lookup."""
    def __init__(self, bootstrap):
        self.bootstrap = bootstrap
        self.sequence = 0
        self.session = None
        self.active = None
        self.lock = threading.Lock()

    def close(self):
        with self.lock:
            connection = self.active
        if connection is not None:
            if connection.sock is not None:
                try:
                    connection.sock.shutdown(socket.SHUT_RDWR)
                except OSError:
                    pass
            connection.close()

    def _post(self, message, *, notification=False, initializing=False):
        payload = json_text(message).encode("utf-8")
        require(len(payload) <= WIRE_LIMIT, "WORKER_REQUEST_TOO_LARGE")
        remaining = self.bootstrap.remaining()
        require(remaining > 0, "TIMED_OUT")
        endpoint = self.bootstrap.endpoint
        host = "127.0.0.1" if endpoint.hostname == "localhost" else endpoint.hostname
        connection = http.client.HTTPConnection(host, endpoint.port, timeout=min(2, remaining))
        with self.lock:
            require(self.active is None, "CONCURRENT_WORKER_HTTP")
            self.active = connection
        headers = {"Authorization": "Bearer " + self.bootstrap.capability,
                   "Content-Type": "application/json", "Accept": "application/json"}
        if self.session is not None:
            headers["Mcp-Session-Id"] = self.session
            headers["MCP-Protocol-Version"] = PROTOCOL
        try:
            connection.request("POST", endpoint.path, body=payload, headers=headers)
            response = connection.getresponse()
            require(response.status not in {301, 302, 303, 307, 308}, "WORKER_REDIRECT_REFUSED")
            require(response.status == (202 if notification else 200), "WORKER_HTTP_" + str(response.status))
            length = response.getheader("Content-Length")
            if length is not None:
                require(length.isdecimal() and int(length) <= WIRE_LIMIT, "WORKER_RESPONSE_TOO_LARGE")
            raw = response.read(WIRE_LIMIT + 1)
            require(len(raw) <= WIRE_LIMIT, "WORKER_RESPONSE_TOO_LARGE")
            session = response.getheader("Mcp-Session-Id")
            if initializing:
                require(isinstance(session, str) and IDENTIFIER.fullmatch(session), "INVALID_MCP_SESSION")
                self.session = session
            elif session is not None:
                require(session == self.session, "MCP_SESSION_CHANGED")
            if notification:
                require(not raw, "INVALID_NOTIFICATION_RESPONSE")
                return None
            require(response.getheader("Content-Type", "").split(";", 1)[0].strip() == "application/json",
                    "INVALID_WORKER_CONTENT_TYPE")
            value = strict_json(raw.decode("utf-8"))
            require(isinstance(value, dict) and value.get("jsonrpc") == "2.0" and value.get("id") == message["id"],
                    "WORKER_RPC_IDENTITY_MISMATCH")
            require("error" not in value and isinstance(value.get("result"), dict), "WORKER_RPC_ERROR")
            return value["result"]
        except (OSError, http.client.HTTPException):
            raise TransportUncertain("WORKER_HTTP_RESPONSE_UNCERTAIN") from None
        finally:
            with self.lock:
                self.active = None
            connection.close()

    def request(self, method, params, *, initializing=False):
        self.sequence += 1
        return self._post({"jsonrpc": "2.0", "id": "rpc-" + str(self.sequence), "method": method, "params": params},
                          initializing=initializing)

    def initialize(self):
        response = self.request("initialize", {"protocolVersion": PROTOCOL, "capabilities": {},
                                "clientInfo": {"name": "edt_external_codex_worker", "version": "1"}}, initializing=True)
        require(response.get("protocolVersion") == PROTOCOL, "MCP_PROTOCOL_MISMATCH")
        self._post({"jsonrpc": "2.0", "method": "notifications/initialized"}, notification=True)
        tools = self.request("tools/list", {})
        require(tools.get("nextCursor") is None and isinstance(tools.get("tools"), list), "INVALID_SERVICE_CATALOG")
        names = [tool.get("name") for tool in tools["tools"] if isinstance(tool, dict)]
        require(len(names) == 3 and set(names) == {"worker_catalog", "worker_call", "worker_finalize"},
                "INVALID_SERVICE_CATALOG")

    def tool(self, name, arguments):
        result = self.request("tools/call", {"name": name, "arguments": arguments})
        content = result.get("content")
        require(type(result.get("isError")) is bool and isinstance(content, list) and len(content) == 1
                and isinstance(content[0], dict) and content[0].get("type") == "text"
                and isinstance(content[0].get("text"), str), "INVALID_SERVICE_ENVELOPE")
        value = strict_json(content[0]["text"])
        require(isinstance(value, dict), "INVALID_SERVICE_RESULT")
        if result["isError"]:
            code = value.get("code")
            require(value.get("ok") is False and isinstance(code, str) and IDENTIFIER.fullmatch(code),
                    "INVALID_SERVICE_ERROR")
            safe_text(code, self.bootstrap.capability)
            raise ServiceFailure(code)
        return value


class ExternalCodexWorker:
    def __init__(self, bootstrap, *, host=None, server_factory=CodexAppServer, cancellation=None):
        self.bootstrap = bootstrap
        self.host = host if host is not None else ScopedMcpClient(bootstrap)
        self.server_factory = server_factory
        self.cancellation = cancellation if cancellation is not None else threading.Event()
        self.started = time.monotonic()
        self.client = None
        self.thread_id = None
        self.turn_id = None
        self.terminal = None
        self.interrupt_ack = False
        self.stopping = False
        self.pending = deque()
        self.active_call = None
        self.offered = set()
        self.server_requests = set()
        self.steps = 0
        self.text = []
        self.text_bytes = 0
        self.usage = None
        self.invalid_usage = False
        self.catalog = None
        self.tools = {}
        self.cleanup = []
        self.acknowledged = False
        self.journal_bytes = 0
        self.state_verification_required = False
        self.model_task = None

    def _check(self):
        require(not self.cancellation.is_set(), "CANCELLED")
        require(self.bootstrap.remaining() > 0, "TIMED_OUT")

    def _journal(self, value):
        text = safe_text(json_text(value), self.bootstrap.capability) + "\n"
        raw = text.encode("utf-8")
        require(self.journal_bytes + len(raw) <= 16 * 1024 * 1024, "CONTROLLER_JOURNAL_TOO_LARGE")
        with (self.bootstrap.output / "controller-journal.ndjson").open("ab") as stream:
            stream.write(raw)
            stream.flush()
            os.fsync(stream.fileno())
        self.journal_bytes += len(raw)

    def _catalog(self):
        value = self.bootstrap.value
        response = self.host.tool("worker_catalog", {"protocol_version": 1, "job_id": value["job_id"],
                    "attempt": value["attempt"], "specification_sha256": value["specification_sha256"]})
        text = safe_text(response.get("catalog_json"), self.bootstrap.capability)
        require(type(response.get("protocol_version")) is int and response["protocol_version"] == 1
                and response.get("catalog_sha256") == value["catalog_sha256"]
                and digest(text) == value["catalog_sha256"], "CATALOG_HASH_MISMATCH")
        catalog = strict_json(text)
        require(isinstance(catalog, dict), "INVALID_CATALOG")
        for key in ("protocol_version", "job_id", "attempt", "specification_sha256", "lease_id",
                    "deadline_epoch_ms", "max_steps", "timeout_ms"):
            require(type(catalog.get(key)) is type(value[key]) and catalog[key] == value[key], "CATALOG_IDENTITY_MISMATCH")
        require(isinstance(catalog.get("host_build"), str) and catalog["host_build"], "INVALID_HOST_BUILD")
        messages = catalog.get("prepared_messages")
        require(isinstance(messages, list) and len(messages) == 2 and all(isinstance(item, dict) for item in messages)
                and [item.get("role") for item in messages] == ["SYSTEM", "USER"], "INVALID_PREPARED_MESSAGES")
        for message in messages:
            safe_text(message.get("content"), self.bootstrap.capability)
        tools = catalog.get("tools")
        require(isinstance(tools, list) and 1 <= len(tools) <= 30, "INVALID_ASSIGNED_TOOLS")
        for tool in tools:
            require(isinstance(tool, dict) and isinstance(tool.get("name"), str)
                    and IDENTIFIER.fullmatch(tool["name"]) and tool["name"] not in self.tools
                    and isinstance(tool.get("description"), str) and isinstance(tool.get("input_schema"), dict)
                    and "annotations" in tool and (tool["annotations"] is None or isinstance(tool["annotations"], dict))
                    and type(tool.get("returns_control")) is bool, "INVALID_ASSIGNED_TOOL")
            self.tools[tool["name"]] = tool
        self.catalog = catalog
        self._journal({"event": "catalog_verified", "catalog_sha256": value["catalog_sha256"],
                       "tool_names": list(self.tools)})

    def _command(self):
        command = [self.bootstrap.controller["codex_executable"], "app-server", "--stdio", "--strict-config"]
        overrides = ["features." + name + "=false" for name in DISABLED_FEATURES + CONFIG_FEATURES]
        overrides += ["features.code_mode_host=true", "features.plugins=false", 'model_provider="openai"',
                      'web_search="disabled"', "project_doc_max_bytes=0", "skills.include_instructions=false",
                      "skills.bundled.enabled=false"]
        for override in overrides:
            command += ["-c", override]
        return command

    def _environment(self):
        environment = os.environ.copy()
        # Bearer-like inherited values are never made available to the model process.
        environment = {key: value for key, value in environment.items()
                       if self.bootstrap.capability not in key and self.bootstrap.capability not in value}
        environment["CODEX_HOME"] = self.bootstrap.controller["codex_home"]
        for name in ("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "http_proxy", "https_proxy", "all_proxy"):
            environment[name] = self.bootstrap.controller["proxy_uri"]
        for name in ("NO_PROXY", "no_proxy"):
            environment[name] = "127.0.0.1,localhost,::1"
        return environment

    def _new_server(self, command, directory):
        self._check()
        return self.server_factory(command, self.bootstrap.controller["working_directory"],
                    self.bootstrap.output / directory, self._environment(), record_payloads=False,
                    preserve_numbers=True, write_timeout=min(2, self.bootstrap.remaining()), close_timeout=5)

    def _rpc(self, method, params, *, early_calls=False):
        self._check()
        result = self.client.request(method, params, timeout=min(15, self.bootstrap.remaining()),
                                     allow_server_requests=early_calls, check=None if early_calls else self._check)
        if not early_calls:
            self._check()
        return result

    def _initialize_server(self):
        self._rpc("initialize", {"clientInfo": {"name": "edt_confined_external_worker", "version": "1"},
                                "capabilities": {"experimentalApi": True}})
        self.client.send({"method": "initialized", "params": {}}, timeout=min(2, self.bootstrap.remaining()))

    def _close_server(self):
        if self.client is None:
            return
        cleanup = self.client.close()
        self.cleanup.append(cleanup)
        self.client = None
        require(cleanup.get("reader_stopped") is True and cleanup.get("writer_stopped") is True
                and cleanup.get("stderr_stopped") is True and cleanup.get("tracker_stopped") is True
                and cleanup.get("process_tracking_verified", True) is True
                and not cleanup.get("remaining_child_pids"), "CODEX_CLEANUP_INCOMPLETE")

    def _feature_flags(self):
        flags = {}
        cursors = set()
        cursor = None
        for page_index in range(32):
            parameters = {"limit": 100}
            if cursor is not None:
                parameters["cursor"] = cursor
            page = self._rpc("experimentalFeature/list", parameters)
            data = page.get("data")
            require(isinstance(data, list), "INVALID_FEATURE_PAGE")
            require(len(flags) + len(data) <= 4096, "FEATURE_COUNT_LIMIT")
            for item in data:
                require(isinstance(item, dict) and isinstance(item.get("name"), str) and item["name"]
                        and type(item.get("enabled")) is bool, "INVALID_FEATURE_ENTRY")
                require(item["name"] not in flags, "DUPLICATE_FEATURE_NAME")
                flags[item["name"]] = item["enabled"]
            following = page.get("nextCursor")
            if following is None:
                self._journal({"event": "feature_catalog_complete", "pages": page_index + 1, "feature_count": len(flags)})
                return flags
            require(isinstance(following, str), "INVALID_FEATURE_CURSOR")
            require(following not in cursors, "FEATURE_CURSOR_CYCLE")
            cursors.add(following)
            cursor = following
        raise ControllerFailure("FEATURE_PAGE_LIMIT")

    def _start_model(self):
        self._check()
        try:
            import psutil
            current = psutil.Process()
            require(current.is_running() and current.create_time() > 0, "PYTHON_PSUTIL_UNAVAILABLE")
        except Exception as failure:
            self._journal({"event": "runtime_preflight_failed", "dependency": "psutil",
                           "exception_type": type(failure).__name__})
            raise ControllerFailure("PYTHON_PSUTIL_UNAVAILABLE") from None
        command = self._command()
        self.client = self._new_server(command, "probe")
        self._initialize_server()
        config_params = {"cwd": self.bootstrap.controller["working_directory"], "includeLayers": False}
        config = self._rpc("config/read", config_params).get("config")
        require(isinstance(config, dict) and isinstance(config.get("mcp_servers", {}), dict), "INVALID_CODEX_CONFIG")
        disabled = "{" + ",".join(json.dumps(name, ensure_ascii=False) + "={enabled=false}"
                                    for name in sorted(config.get("mcp_servers", {}))) + "}"
        require(len(disabled) <= 24000, "MCP_POLICY_TOO_LARGE")
        self._close_server()
        require(not self.cleanup[-1].get("forced") and self.cleanup[-1].get("exit_code") == 0,
                "CODEX_PROBE_CLEANUP_FAILED")
        self.client = self._new_server(command + ["-c", "mcp_servers=" + disabled], "session")
        self._initialize_server()
        account = self._rpc("account/read", {"refreshToken": False}).get("account")
        require(isinstance(account, dict) and account.get("type") == "chatgpt", "SUBSCRIPTION_AUTH_REQUIRED")
        flags = self._feature_flags()
        require(all(flags.get(name) is False for name in DISABLED_FEATURES) and flags.get("code_mode_host") is True,
                "UNVERIFIED_CODEX_FEATURE_POLICY")
        effective = self._rpc("config/read", config_params).get("config")
        require(isinstance(effective, dict) and isinstance(effective.get("features"), dict)
                and all(effective["features"].get(name) is False for name in CONFIG_FEATURES),
                "UNVERIFIED_CODEX_CONFIG_POLICY")
        servers = effective.get("mcp_servers", {})
        require(isinstance(servers, dict) and all(isinstance(server, dict) and server.get("enabled") is False
                                                for server in servers.values()), "INHERITED_MCP_ENABLED")
        require(set(config.get("mcp_servers", {})).issubset(servers), "INHERITED_MCP_OVERRIDE_MISSING")
        definitions = [{"type": "function", "name": tool["name"], "description": tool["description"],
                        "inputSchema": tool["input_schema"]} for tool in self.tools.values()]
        profile = self.bootstrap.controller
        thread = self._rpc("thread/start", {"model": profile["model"], "cwd": profile["working_directory"],
                    "approvalPolicy": "never", "sandbox": "read-only", "ephemeral": True,
                    "allowProviderModelFallback": False, "baseInstructions": self.catalog["prepared_messages"][0]["content"],
                    "developerInstructions": "Use only assigned dynamic tools. Ask the architect on contradictions.",
                    "dynamicTools": definitions}).get("thread")
        require(isinstance(thread, dict) and isinstance(thread.get("id"), str) and thread["id"], "INVALID_THREAD_ID")
        self.thread_id = thread["id"]
        servers = self._rpc("mcpServerStatus/list", {"threadId": self.thread_id, "detail": "toolsAndAuthOnly", "limit": 100})
        require(servers.get("nextCursor") is None and isinstance(servers.get("data"), list)
                and all(isinstance(server, dict) and server.get("runtimeStatus") == "disabled"
                        and isinstance(server.get("tools"), dict) and not server["tools"] for server in servers["data"]),
                "INHERITED_MCP_RUNTIME_ENABLED")
        turn = self._rpc("turn/start", {"threadId": self.thread_id, "model": profile["model"],
                    "effort": profile["reasoning_effort"], "input": [{"type": "text", "text":
                    self.catalog["prepared_messages"][1]["content"]}]}, early_calls=True).get("turn")
        require(isinstance(turn, dict) and isinstance(turn.get("id"), str) and turn["id"], "INVALID_TURN_ID")
        self.turn_id = turn["id"]
        self._check()
        self._journal({"event": "model_started", "thread_id": self.thread_id, "turn_id": self.turn_id,
                       "model": profile["model"], "reasoning_effort": profile["reasoning_effort"]})

    def _observe_usage(self, params):
        self._journal({"event": "model_usage_observed", "parameters": params})
        usage = params.get("tokenUsage")
        total = usage.get("total") if isinstance(usage, dict) else None
        if not isinstance(total, dict) or any(type(total.get(key)) is not int or total[key] < 0
                    for key in ("inputTokens", "outputTokens", "totalTokens")) \
                or total["inputTokens"] + total["outputTokens"] != total["totalTokens"]:
            self.invalid_usage = True
            return
        reported = {key: total[key] for key in ("inputTokens", "outputTokens", "totalTokens")}
        for key, maximum in (("cachedInputTokens", total["inputTokens"]),
                             ("cacheWriteInputTokens", total["inputTokens"]),
                             ("cacheWriteTokens", total["inputTokens"]),
                             ("reasoningOutputTokens", total["outputTokens"])):
            if key not in total:
                continue
            if type(total[key]) is not int or not 0 <= total[key] <= maximum:
                self.invalid_usage = True
                return
            reported[key] = total[key]
        written = reported.get("cacheWriteInputTokens", reported.get("cacheWriteTokens", 0))
        if ("cacheWriteInputTokens" in reported and "cacheWriteTokens" in reported
                and reported["cacheWriteInputTokens"] != reported["cacheWriteTokens"]) \
                or reported.get("cachedInputTokens", 0) + written > total["inputTokens"]:
            self.invalid_usage = True
            return
        self.usage = reported

    def _stopped_reply(self, message):
        self.client.send({"id": message["id"], "result": {"success": False, "contentItems": [{"type": "inputText",
                    "text": '{"ok":false,"code":"TOOL_NOT_EXECUTED","message":"Worker stopped by its owner","data":{}}'}]}}, timeout=2)

    def _event(self, message):
        require(isinstance(message, dict), "INVALID_CODEX_EVENT")
        if "method" not in message:
            require(self.stopping and message.get("id") == "controller-interrupt" and "error" not in message
                    and isinstance(message.get("result"), dict), "UNEXPECTED_CODEX_RESPONSE")
            self.interrupt_ack = True
            return
        method = message["method"]
        params = message.get("params", {})
        require(isinstance(method, str) and isinstance(params, dict), "INVALID_CODEX_EVENT")
        require(method != "hook/started" and not (method == "mcpServer/startupStatus/updated"
                                                  and params.get("status") == "starting"), "INHERITED_CODEX_ACTIVITY")
        if "threadId" in params:
            require(params["threadId"] == self.thread_id, "CODEX_THREAD_MISMATCH")
        if "turnId" in params:
            require(params["turnId"] == self.turn_id, "CODEX_TURN_MISMATCH")
        if method.startswith("item/") or method == "thread/tokenUsage/updated":
            require(params.get("threadId") == self.thread_id and params.get("turnId") == self.turn_id,
                    "CODEX_EVENT_IDENTITY_MISSING")
        if method == "item/tool/call":
            require("id" in message and (type(message["id"]) is int or isinstance(message["id"], str)), "INVALID_SDK_REQUEST_ID")
            request_id = json_text(message["id"])
            require(request_id not in self.server_requests and isinstance(params.get("callId"), str)
                    and params["callId"] and params["callId"] not in self.offered, "REPEATED_SDK_CALL_IDENTITY")
            require(params.get("namespace") is None and params.get("tool") in self.tools
                    and isinstance(params.get("arguments"), dict), "UNASSIGNED_CODEX_TOOL")
            safe_text(json_text(params["arguments"]), self.bootstrap.capability)
            self.server_requests.add(request_id)
            self.offered.add(params["callId"])
            require(len(self.server_requests) <= 128, "SDK_CALL_BOUND_EXCEEDED")
            if self.stopping:
                self._stopped_reply(message)
            else:
                require(len(self.pending) < 16, "PENDING_SDK_CALL_BOUND_EXCEEDED")
                self.pending.append(message)
            return
        require("id" not in message, "UNEXPECTED_CODEX_SERVER_REQUEST")
        if method in {"item/started", "item/completed"}:
            item = params.get("item")
            require(isinstance(item, dict) and item.get("type") in ITEM_TYPES, "UNASSIGNED_CODEX_OPERATION")
            if method == "item/completed" and item["type"] == "agentMessage":
                text = safe_text(item.get("text"), self.bootstrap.capability)
                self.text_bytes += len(text.encode("utf-8"))
                require(self.text_bytes <= CodexAppServer.MAX_MESSAGE, "MODEL_FINAL_TOO_LARGE")
                self.text.append(text)
        elif method == "thread/tokenUsage/updated":
            self._observe_usage(params)
        elif method == "turn/completed":
            turn = params.get("turn")
            require(isinstance(turn, dict) and params.get("threadId") == self.thread_id and turn.get("id") == self.turn_id
                    and turn.get("status") in {"completed", "interrupted", "failed"}, "INVALID_COMPLETED_TURN")
            require(self.terminal is None, "REPEATED_COMPLETED_TURN")
            self.terminal = turn

    def _pump(self, timeout=0.02):
        try:
            self._event(self.client.next_event(timeout))
        except TimeoutError:
            pass

    def _host_operation(self, name, arguments, *, checking=True):
        """Keep the bounded SDK reader draining while the one host request is in flight."""
        result = queue.Queue(maxsize=1)

        def perform():
            try:
                result.put((True, self.host.tool(name, arguments)))
            except Exception as failure:
                result.put((False, failure))

        task = threading.Thread(target=perform, daemon=True, name="external-worker-http")
        self.model_task = task
        task.start()
        operation_deadline = time.monotonic() + max(0.1, min(5, self.bootstrap.remaining()))
        try:
            while task.is_alive():
                if checking:
                    self._check()
                else:
                    require(time.monotonic() < operation_deadline, "FINALIZE_UNACKNOWLEDGED")
                if self.client is not None and self.turn_id is not None:
                    self._pump()
                else:
                    task.join(timeout=0.02)
            success, value = result.get_nowait()
            if not success:
                raise value
            return value
        finally:
            if task.is_alive():
                self.host.close()
                task.join(timeout=3)
            require(not task.is_alive(), "WORKER_HTTP_TASK_UNSETTLED")
            self.model_task = None

    def _pause(self):
        deadline = time.monotonic() + 0.05
        while time.monotonic() < deadline:
            self._check()
            self._pump(min(0.02, deadline - time.monotonic()))

    def _execute_call(self, message):
        self.active_call = message
        self._check()
        require(self.steps < self.bootstrap.value["max_steps"], "STEP_LIMIT")
        require(self.terminal is None, "MODEL_ENDED_WITH_PENDING_TOOL")
        self.steps += 1
        params = message["params"]
        call_id = "call-" + str(self.steps)
        dispatch = {"protocol_version": 1, "action": "dispatch", "catalog_sha256": self.bootstrap.value["catalog_sha256"],
                    "call_id": call_id, "call_sequence": self.steps, "tool": params["tool"], "arguments": params["arguments"]}
        expected_hash = canonical_request_hash(dispatch)
        self._journal({"event": "call_prepared", "sdk_request_id": message["id"], "sdk_call_id": params["callId"],
                       "thread_id": self.thread_id, "turn_id": self.turn_id, "dispatch": dispatch,
                       "request_sha256": expected_hash})
        operation = dispatch
        while True:
            self._check()
            try:
                response = self._host_operation("worker_call", operation)
            except TransportUncertain:
                operation = {"protocol_version": 1, "action": "result", "call_id": call_id}
                self._pause()
                continue
            except ServiceFailure as failure:
                if failure.code == "WORKER_CALL_NOT_FOUND" and operation["action"] == "result":
                    operation = dispatch
                    self._pause()
                    continue
                if failure.code == "BUSY" and operation["action"] == "dispatch":
                    # A BUSY request was never admitted. Preserve the exact unconsumed ID/sequence.
                    self._pause()
                    continue
                raise
            require(type(response.get("protocol_version")) is int and response["protocol_version"] == 1
                    and response.get("call_id") == call_id
                    and response.get("request_sha256") == expected_hash
                    and response.get("state") in {"CLAIMED", "RUNNING", "SETTLED"}, "WORKER_CALL_RECEIPT_MISMATCH")
            if response["state"] == "SETTLED":
                break
            operation = {"protocol_version": 1, "action": "result", "call_id": call_id}
            self._pause()
        text = safe_text(response.get("model_result_text"), self.bootstrap.capability)
        result = response.get("tool_result")
        require(isinstance(result, dict) and type(result.get("ok")) is bool and isinstance(result.get("code"), str)
                and result["code"].strip() and isinstance(result.get("message"), str) and result["message"].strip()
                and "data" in result
                and response.get("result_sha256") == digest(text) and strict_json(text) == result,
                "WORKER_RESULT_RECEIPT_MISMATCH")
        disposition = response.get("disposition")
        require(disposition in {"CONTINUE", "RETURN_CONTROL", "STOP_ERROR"}, "INVALID_WORKER_DISPOSITION")
        require(not self.tools[params["tool"]]["returns_control"] or disposition != "CONTINUE",
                "TRUSTED_CONTROL_DISPOSITION_MISSING")
        require(disposition != "RETURN_CONTROL" or result["ok"], "INVALID_CONTROL_SUCCESS")
        require(disposition != "STOP_ERROR" or not result["ok"], "INVALID_CONTROL_FAILURE")
        self._journal({"event": "call_settled", "call_id": call_id, "result_sha256": response["result_sha256"],
                       "disposition": disposition, "ok": result["ok"]})
        if disposition != "CONTINUE":
            self._stop_turn()
            return ("COMPLETED" if disposition == "RETURN_CONTROL" else "FAILED",
                    "returned_control" if disposition == "RETURN_CONTROL" else "failed", result["message"])
        if self.steps >= self.bootstrap.value["max_steps"]:
            self._stop_turn()
            return "FAILED", "step_limit", "Worker step limit reached"
        reply = {"id": message["id"], "result": {"success": result["ok"],
                 "contentItems": [{"type": "inputText", "text": text}]}}
        if len((json_text(reply) + "\n").encode("utf-8")) > CodexAppServer.MAX_MESSAGE:
            self.state_verification_required = True
            raise ControllerFailure("RESULT_TOO_LARGE")
        require(self.terminal is None, "MODEL_ENDED_WITH_PENDING_TOOL")
        self.client.send(reply, timeout=min(2, self.bootstrap.remaining()))
        self.active_call = None
        return None

    def _stop_turn(self):
        if self.client is None or self.turn_id is None or self.terminal is not None:
            return
        if not self.stopping:
            self.stopping = True
            # Interrupt admission before any stopped reply can resume model inference.
            self.client.send({"id": "controller-interrupt", "method": "turn/interrupt",
                              "params": {"threadId": self.thread_id, "turnId": self.turn_id}}, timeout=2)
            if self.active_call is not None:
                self._stopped_reply(self.active_call)
                self.active_call = None
            while self.pending:
                self._stopped_reply(self.pending.popleft())
        deadline = time.monotonic() + 5
        while not self.interrupt_ack or self.terminal is None:
            require(time.monotonic() < deadline, "CODEX_INTERRUPT_UNSETTLED")
            self._pump(min(0.1, deadline - time.monotonic()))
        require(self.terminal.get("status") == "interrupted", "CODEX_INTERRUPT_TERMINAL_MISMATCH")

    def _model_loop(self):
        while True:
            self._check()
            if self.pending:
                outcome = self._execute_call(self.pending.popleft())
                if outcome is not None:
                    return outcome
            elif self.terminal is not None:
                require(self.terminal.get("status") == "completed" and self.terminal.get("error") is None and self.text,
                        "MODEL_TURN_FAILED")
                self.steps += 1
                require(self.steps <= self.bootstrap.value["max_steps"], "STEP_LIMIT")
                return "COMPLETED", "model_final", "".join(self.text)
            else:
                self._pump(0.1)

    def _accounting(self):
        receipt = {"usage_status": "invalid" if self.invalid_usage else "unavailable" if self.usage is None else "reported_at_close",
                   "cost_status": "unavailable", "http_request_count_status": "unavailable", "provenance": "controller",
                   "usage_scope": "codex_app_server_thread_token_usage_total"}
        if self.usage is not None:
            receipt["reported_usage"] = self.usage
        return receipt

    def _finalize(self, status, reason, text):
        profile = self.bootstrap.controller
        execution = {"termination_reason": reason, "model_steps": self.steps, "model": profile["model"],
                     "reasoning_effort": profile["reasoning_effort"], "network_route": profile["network_route"],
                     "duration_ms": max(0, int((time.monotonic() - self.started) * 1000)), "provenance": "controller",
                     "profile_manifest_sha256": profile["profile_manifest_sha256"], "profile_manifest_authority": "host",
                     "thread_id": self.thread_id, "turn_id": self.turn_id,
                     "state_verification_required": self.state_verification_required}
        arguments = {"protocol_version": 1, "catalog_sha256": self.bootstrap.value["catalog_sha256"],
                     "finalization_id": "final-1", "candidate_status": status,
                     "candidate_text": safe_text(text, self.bootstrap.capability),
                     "execution_receipt": execution, "accounting_receipt": self._accounting()}
        self._journal({"event": "finalization_prepared", "arguments": arguments})
        while True:
            try:
                ack = self._host_operation("worker_finalize", arguments, checking=False)
            except TransportUncertain:
                require(self.bootstrap.remaining() > 0 and not self.cancellation.is_set(), "FINALIZE_UNACKNOWLEDGED")
                continue
            require(type(ack.get("protocol_version")) is int and ack["protocol_version"] == 1
                    and ack.get("finalization_id") == "final-1"
                    and ack.get("state") == "ACKNOWLEDGED", "FINALIZE_ACK_MISMATCH")
            self.acknowledged = True
            self._journal({"event": "finalization_acknowledged", "finalization_id": "final-1"})
            return

    def run(self):
        outcome = ("FAILED", "failed", "CONTROLLER_SETUP_FAILED")
        failure_code = None
        cleanup_failure = None
        self.bootstrap.output.mkdir(parents=True, exist_ok=True)
        require(not any((self.bootstrap.output / name).exists() for name in
                        ("controller-result.json", "controller-journal.ndjson", "probe", "session")), "OUTPUT_ALREADY_USED")
        try:
            self._check()
            self.host.initialize()
            self._catalog()
            self._start_model()
            outcome = self._model_loop()
        except Exception as failure:
            failure_code = failure.code if isinstance(failure, ControllerFailure) else "CODEX_PROTOCOL_FAILED"
            self.state_verification_required = self.state_verification_required or self.steps > 0
            reason = {"CANCELLED": "cancelled", "TIMED_OUT": "timed_out", "STEP_LIMIT": "step_limit"}.get(failure_code, "failed")
            outcome = ("FAILED", reason, failure_code)
            try:
                self._stop_turn()
            except Exception:
                cleanup_failure = "CODEX_INTERRUPT_UNSETTLED"
        try:
            if self.catalog is not None:
                self._finalize(*outcome)
        except Exception as failure:
            failure_code = failure_code or (failure.code if isinstance(failure, ControllerFailure) else "FINALIZE_FAILED")
        finally:
            self.host.close()
            try:
                self._close_server()
            except Exception:
                cleanup_failure = "CODEX_CLEANUP_INCOMPLETE"
        result = {"schema_version": 1, "candidate_status": outcome[0], "termination_reason": outcome[1],
                  "model_steps": self.steps, "finalize_acknowledged": self.acknowledged,
                  "failure_code": failure_code, "cleanup_failure": cleanup_failure,
                  "cleanup": self.cleanup, "state_verification_required": self.state_verification_required}
        atomic_json(self.bootstrap.output / "controller-result.json", result)
        return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bootstrap", type=Path, required=True)
    arguments = parser.parse_args(argv)
    cancellation = threading.Event()
    for name in ("SIGINT", "SIGTERM"):
        if hasattr(signal, name):
            signal.signal(getattr(signal, name), lambda signum, frame: cancellation.set())
    try:
        bootstrap = Bootstrap.read(arguments.bootstrap, Path(__file__))
        watcher = ParentInputWatch(sys.stdin.fileno(), cancellation)
        watcher.start()
        try:
            result = ExternalCodexWorker(bootstrap, cancellation=cancellation).run()
        finally:
            watcher.close()
        success = result["finalize_acknowledged"] and not result["failure_code"] and not result["cleanup_failure"]
        print(json.dumps({"status": "acknowledged" if success else "failed", "model_steps": result["model_steps"]}))
        return 0 if success else 1
    except Exception as failure:
        code = failure.code if isinstance(failure, ControllerFailure) else "CONTROLLER_SETUP_FAILED"
        print(json.dumps({"status": "failed", "code": code}))
        return 1


if __name__ == "__main__":
    raise SystemExit(main())

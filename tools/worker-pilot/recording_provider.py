"""Recording OpenRouter adapter with durable request and monetary admission."""

import argparse
from copy import deepcopy
from datetime import datetime, timezone
from decimal import Decimal, InvalidOperation
import hashlib
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import importlib.util
import json
import math
import os
from pathlib import Path
import re
import threading
import time
from urllib.parse import urlsplit


MODEL = "deepseek/deepseek-v4.1-flash"
UPSTREAM = "https://openrouter.ai/api/v1/chat/completions"
REQUEST_LIMIT = 6
TOKEN_LIMIT = 2048
REQUEST_TIMEOUT_SECONDS = 180
MAX_REQUEST_BYTES = 2 * 1024 * 1024


def money(value, allow_zero=False):
    try:
        parsed = Decimal(str(value))
    except InvalidOperation:
        raise ValueError("A finite monetary value is required") from None
    if not parsed.is_finite() or parsed < 0 or (not allow_zero and parsed == 0):
        raise ValueError("A positive finite monetary value is required")
    return parsed


def seal_path(budget_file):
    path = Path(budget_file).resolve()
    return path.with_name(path.name + ".sealed")


def seal_budget(budget_file, reason="authorized_trial_finished"):
    """Revoke admission using a marker independent of the owner's JSON writes.

    The proxy remains the sole writer of counters and pending-request state.
    A durably reserved request may settle after revocation. The marker survives
    that settlement and every restart of the same budget.
    """
    if not isinstance(reason, str) or re.fullmatch(r"[A-Za-z0-9_.-]{1,120}", reason) is None:
        raise ValueError("Invalid grant seal reason")
    marker = seal_path(budget_file)
    try:
        with marker.open("x", encoding="utf-8") as stream:
            json.dump({"schema_version": 1, "reason": reason,
                       "sealed_at": datetime.now(timezone.utc).isoformat()}, stream)
            stream.flush()
            os.fsync(stream.fileno())
    except FileExistsError:
        pass
    return {"sealed": marker.exists() or marker.is_symlink(), "marker_file": str(marker)}


class ProxyRejected(Exception):
    def __init__(self, code, status=400):
        super().__init__(code)
        self.code = code
        self.status = status


def load_helper(path):
    path = Path(path).resolve(strict=True)
    spec = importlib.util.spec_from_file_location("worker_external_audit_helper", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def parse_response(raw):
    def invalid_constant(_value):
        raise ValueError("Non-finite JSON number")
    return json.loads(raw.decode("utf-8"), parse_constant=invalid_constant)


class BudgetOwner:
    """Hold the OS-owned lock for the proxy lifetime, including across Python threads."""
    def __init__(self, path):
        self.handle = path.open("a+b")
        try:
            if self.handle.tell() == 0:
                self.handle.write(b"\0")
                self.handle.flush()
            self.handle.seek(0)
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(self.handle.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(self.handle.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BaseException:
            self.handle.close()
            raise

    def close(self):
        self.handle.close()


class RoutedAuditHelper:
    """Keep audit persistence while requiring an explicit HTTP CONNECT route."""

    def __init__(self, helper, proxy_uri):
        proxy = urlsplit(proxy_uri)
        if (proxy.scheme != "http" or not proxy.hostname or proxy.port is None
                or not 1 <= proxy.port <= 65535 or proxy.username is not None
                or proxy.password is not None or proxy.path not in {"", "/"}
                or proxy.query or proxy.fragment):
            raise ValueError("An explicit HTTP proxy without credentials is required")
        self.helper = helper
        self.proxy = proxy
        self.route_info = {"network_route": "system-proxy", "proxy_uri": proxy_uri,
                           "transport": "https_over_explicit_http_connect", "direct_fallback": False}

    def __getattr__(self, name):
        return getattr(self.helper, name)

    def request_bytes(self, url, method, headers, payload, timeout):
        target = urlsplit(url)
        if (target.scheme != "https" or target.hostname != "openrouter.ai"
                or target.port not in {None, 443} or target.username is not None
                or target.password is not None or target.fragment):
            raise ValueError("Only the HTTPS OpenRouter origin is permitted")
        connection = http.client.HTTPSConnection(self.proxy.hostname, self.proxy.port, timeout=timeout)
        try:
            connection.set_tunnel(target.hostname, 443)
            path = target.path or "/"
            if target.query:
                path += "?" + target.query
            connection.request(method, path, body=payload, headers=headers)
            response = connection.getresponse()
            return response.status, dict(response.getheaders()), response.read()
        finally:
            connection.close()


class RecordingProvider:
    def __init__(self, helper, output, budget_file, *, spend_limit_usd=None,
                 input_price_per_million=None, output_price_per_million=None, request_limit=REQUEST_LIMIT,
                 reasoning_effort="none"):
        if type(request_limit) is not int or request_limit <= 0:
            raise ValueError("A positive integer request limit is required")
        if reasoning_effort not in {"none", "high", "xhigh"}:
            raise ValueError("Reasoning effort must be none, high or xhigh")
        self.request_limit = request_limit
        self.spend_policy = None
        prices = (spend_limit_usd, input_price_per_million, output_price_per_million)
        if any(value is not None for value in prices):
            limit, input_price, output_price = [money(value) for value in prices]
            self.spend_policy = {"limit_usd": str(limit),
                                 "input_price_per_million": str(input_price),
                                 "output_price_per_million": str(output_price)}
        self.helper = helper
        self.output = Path(output).resolve()
        self.output.mkdir(parents=True, exist_ok=True)
        self.budget_file = Path(budget_file).resolve()
        self.budget_file.parent.mkdir(parents=True, exist_ok=True)
        self.lock = threading.Lock()
        self.owner = BudgetOwner(self.budget_file.with_name(self.budget_file.name + ".lock"))
        reasoning = {"enabled": False} if reasoning_effort == "none" else {"effort": reasoning_effort}
        self.config = {"schema_version": 1, "model": MODEL, "endpoint": UPSTREAM,
                       "request_limit": self.request_limit, "max_tokens": TOKEN_LIMIT,
                       "reasoning": reasoning,
                       "output": str(self.output), "api_key_environment": "OPENROUTER_API_KEY"}
        if self.spend_policy is not None:
            self.config["spend_policy"] = self.spend_policy
        route_info = getattr(helper, "route_info", None)
        if route_info is not None:
            self.config["network"] = route_info
        try:
            self.state = self._load_budget()
            self.api_key = helper.read_api_key("OPENROUTER_API_KEY")
            if not self.api_key:
                raise ProxyRejected("api_key_unavailable", 503)
        except BaseException:
            self.owner.close()
            raise

    def _is_sealed(self):
        marker = seal_path(self.budget_file)
        return marker.exists() or marker.is_symlink()

    def _load_budget(self, allow_create=True):
        if self._is_sealed():
            raise ProxyRejected("paid_run_sealed", 409)
        if self.budget_file.exists():
            state = json.loads(self.budget_file.read_text(encoding="utf-8"))
            if not isinstance(state, dict) or state.get("configuration") != self.config:
                raise ProxyRejected("budget_configuration_mismatch", 409)
            if not {"reserved_requests", "pending_request", "halted", "halt_reason"} <= state.keys():
                raise ProxyRejected("invalid_budget_state", 409)
            count = state.get("reserved_requests")
            if type(count) is not int or not 0 <= count <= self.request_limit or type(state.get("halted")) is not bool:
                raise ProxyRejected("invalid_budget_state", 409)
            pending = state.get("pending_request")
            if pending is not None and (type(pending) is not int or not 1 <= pending <= count):
                raise ProxyRejected("invalid_budget_state", 409)
            if self.spend_policy is not None:
                accounted = money(state.get("accounted_cost_usd"), allow_zero=True)
                reserved = money(state.get("pending_max_cost_usd"), allow_zero=True)
                if ((pending is None and reserved != 0)
                        or (pending is not None and reserved == 0)
                        or (not state["halted"] and accounted + reserved > money(self.spend_policy["limit_usd"]))):
                    raise ProxyRejected("invalid_budget_state", 409)
            if pending is not None and not state["halted"]:
                state.update(halted=True, halt_reason="interrupted_reserved_request")
                self.helper.atomic_write_json(self.budget_file, state)
            return state
        if not allow_create:
            raise ProxyRejected("budget_state_unavailable", 503)
        state = {"configuration": self.config, "reserved_requests": 0, "pending_request": None,
                 "halted": False, "halt_reason": None, "created_at": self.helper.utc_now()}
        if self.spend_policy is not None:
            state.update(accounted_cost_usd="0", pending_max_cost_usd="0")
        self.helper.atomic_write_json(self.budget_file, state)
        return state

    def close(self):
        self.api_key = ""
        self.owner.close()

    def health(self):
        with self.lock:
            sealed = self._is_sealed()
            halted = self.state["halted"] or sealed
            result = {"status": "halted" if halted else "ready", "model": MODEL,
                    "reserved_requests": self.state["reserved_requests"], "request_limit": self.request_limit,
                    "max_tokens": TOKEN_LIMIT, "halted": halted, "grant_sealed": sealed,
                    "halt_reason": self.state["halt_reason"] or ("authorized_trial_finished" if sealed else None)}
            if self.spend_policy is not None:
                result.update(spend_policy=self.spend_policy,
                              accounted_cost_usd=self.state["accounted_cost_usd"],
                              pending_max_cost_usd=self.state["pending_max_cost_usd"])
            return result

    def complete(self, incoming):
        payload = self._payload(incoming)
        with self.lock:
            if self._is_sealed():
                raise ProxyRejected("paid_run_sealed", 409)
            if self.state["halted"]:
                raise ProxyRejected("paid_run_halted", 409)
            try:
                stored = self._load_budget(allow_create=False)
            except (OSError, ValueError, TypeError):
                self.state.update(halted=True, halt_reason="budget_state_unavailable")
                raise ProxyRejected("budget_state_unavailable", 503) from None
            if stored != self.state:
                self.state.update(halted=True, halt_reason="budget_state_changed")
                raise ProxyRejected("budget_state_changed", 409)
            if stored["halted"]:
                self.state = stored
                raise ProxyRejected("paid_run_halted", 409)
            if self.state["reserved_requests"] >= self.request_limit:
                raise ProxyRejected("request_limit_reached", 429)
            return self._request(payload)

    def _payload(self, incoming):
        if not isinstance(incoming, dict) or incoming.get("model") != MODEL:
            raise ProxyRejected("unexpected_model")
        if incoming.get("stream") not in (None, False):
            raise ProxyRejected("buffered_requests_required")
        messages = incoming.get("messages")
        if not isinstance(messages, list) or not messages:
            raise ProxyRejected("messages_required")
        for message in messages:
            if not isinstance(message, dict) or message.get("role") not in {"system", "user", "assistant", "tool"}:
                raise ProxyRejected("unsupported_message")
            if message.get("content") is not None and not isinstance(message["content"], str):
                raise ProxyRejected("text_messages_required")
        allowed = {"model", "messages", "tools", "tool_choice", "max_tokens", "temperature",
                   "top_p", "stream", "parallel_tool_calls", "stop", "seed", "response_format", "n"}
        if set(incoming) - allowed:
            raise ProxyRejected("unsupported_request_option")
        if type(incoming.get("n", 1)) is not int or incoming.get("n", 1) != 1:
            raise ProxyRejected("one_completion_required")
        requested_tokens = incoming.get("max_tokens", TOKEN_LIMIT)
        if type(requested_tokens) is not int or requested_tokens < 1:
            raise ProxyRejected("invalid_max_tokens")
        payload = deepcopy(incoming)
        payload["max_tokens"] = min(requested_tokens, TOKEN_LIMIT)
        payload["stream"] = False
        payload["reasoning"] = self.config["reasoning"].copy()
        if self.spend_policy is not None:
            payload["provider"] = {"max_price": {
                "prompt": float(self.spend_policy["input_price_per_million"]),
                "completion": float(self.spend_policy["output_price_per_million"]),
                "request": 0}}
        if "effort" in payload["reasoning"]:
            payload.setdefault("provider", {})["require_parameters"] = True
        return payload

    def _request(self, payload):
        proxy_started = time.perf_counter_ns()
        audit_ns = 0

        def write(method, path, value):
            nonlocal audit_ns
            started = time.perf_counter_ns()
            method(path, value)
            audit_ns += time.perf_counter_ns() - started

        maximum_cost = None
        if self.spend_policy is not None:
            # Text-only JSON bytes plus protocol headroom conservatively bound input tokens.
            input_bound = len(json.dumps(payload, ensure_ascii=False, allow_nan=False).encode("utf-8")) + 4096
            maximum_cost = (input_bound * money(self.spend_policy["input_price_per_million"])
                            + payload["max_tokens"] * money(self.spend_policy["output_price_per_million"])) / 1000000
            if money(self.state["accounted_cost_usd"], allow_zero=True) + maximum_cost > money(self.spend_policy["limit_usd"]):
                self.state.update(halted=True, halt_reason="spend_limit_reached")
                write(self.helper.atomic_write_json, self.budget_file, self.state)
                raise ProxyRejected("spend_limit_reached", 429)
            self.state["pending_max_cost_usd"] = str(maximum_cost)
        sequence = self.state["reserved_requests"] + 1
        self.state.update(reserved_requests=sequence, pending_request=sequence)
        run = self.output / f"request-{sequence:04d}"
        try:
            # Reservation is durable before any operation capable of reaching the upstream.
            write(self.helper.atomic_write_json, self.budget_file, self.state)
            run.mkdir(exist_ok=False)
            request_raw = json.dumps(payload, ensure_ascii=False, allow_nan=False).encode("utf-8")
            write(self.helper.atomic_write_bytes, run / "request.json", request_raw)
            receipt = {"schema_version": 1, "request_number": sequence, "started_at": self.helper.utc_now(),
                       "model_requested": MODEL, "max_tokens": payload["max_tokens"],
                       "request_sha256": hashlib.sha256(request_raw).hexdigest(), "raw_saved": False,
                       "status": "reserved", "cost": None, "cost_status": "unavailable",
                       "generation_metadata_status": "deferred_until_after_worker_result"}
            if maximum_cost is not None:
                receipt["maximum_cost_usd"] = str(maximum_cost)
            write(self.helper.atomic_write_json, run / "receipt.json", receipt)
            if self._is_sealed():
                receipt.update(status="grant_sealed_before_transport", completed_at=self.helper.utc_now(),
                               error_code="paid_run_sealed", upstream_wall_ms=0)
                write(self.helper.atomic_write_json, run / "receipt.json", receipt)
                self._timing(run, proxy_started, 0, audit_ns)
                self._settle("authorized_trial_finished", write, {"cost": 0})
                raise ProxyRejected("paid_run_sealed", 409)
            upstream_started = time.perf_counter_ns()
            try:
                status, headers, raw = self.helper.request_bytes(UPSTREAM, "POST", {
                    "Authorization": "Bearer " + self.api_key,
                    "Content-Type": "application/json", "X-OpenRouter-Title": "EDT worker isolated trial",
                    "User-Agent": "CodePilot-Worker-Pilot/0.1",
                }, request_raw, REQUEST_TIMEOUT_SECONDS)
            except Exception as failure:
                upstream_ms = (time.perf_counter_ns() - upstream_started) / 1_000_000
                receipt.update(status="transport_error", error_code="transport_error",
                               transport_error_type=type(failure).__name__, completed_at=self.helper.utc_now(),
                               upstream_wall_ms=upstream_ms)
                write(self.helper.atomic_write_json, run / "receipt.json", receipt)
                self._timing(run, proxy_started, upstream_ms, audit_ns)
                self._settle("transport_error", write)
                raise ProxyRejected("upstream_transport_error", 502) from None
            upstream_ms = (time.perf_counter_ns() - upstream_started) / 1_000_000
            # Exact upstream bytes are committed before status checks or JSON parsing.
            write(self.helper.atomic_write_bytes, run / "raw-response.json", raw)
            receipt.update(raw_saved=True, raw_sha256=hashlib.sha256(raw).hexdigest(), raw_bytes=len(raw),
                           http_status=status, upstream_wall_ms=upstream_ms,
                           response_headers=self._safe_headers(headers))
            write(self.helper.atomic_write_json, run / "receipt.json", receipt)
            reason = None
            try:
                data = parse_response(raw)
                if isinstance(data, dict):
                    receipt["generation_id"] = self._label(data.get("id"))
                    receipt["model"] = self._label(data.get("model"))
                    usage = self._numeric(data.get("usage"))
                    receipt["usage"] = usage if isinstance(usage, dict) else None
                    cost = usage.get("cost") if isinstance(usage, dict) else None
                    if type(cost) in (int, float) and cost >= 0:
                        receipt.update(cost=cost, cost_status="reported_in_completion")
                if not 200 <= status < 300:
                    reason = "http_error"
                else:
                    finish = self._finish(data)
                    receipt["finish_reason"] = finish
                    if finish == "length":
                        reason = "length"
                    elif finish not in {"stop", "tool_calls"}:
                        reason = "unexpected_finish_reason"
            except (ValueError, TypeError, KeyError, UnicodeError):
                reason = "invalid_response" if 200 <= status < 300 else "http_error"
            receipt.update(status=reason or "passed", completed_at=self.helper.utc_now(),
                           audit_write_wall_ms_before_final_receipt=audit_ns / 1_000_000,
                           proxy_wall_ms_before_final_receipt=(time.perf_counter_ns() - proxy_started) / 1_000_000,
                           timing_file="timing.json")
            if reason:
                receipt["error_code"] = reason
            write(self.helper.atomic_write_json, run / "receipt.json", receipt)
            self._timing(run, proxy_started, upstream_ms, audit_ns)
            self._settle(reason, write, receipt)
            return status, self._safe_headers(headers), raw
        except ProxyRejected:
            raise
        except Exception:
            self.state.update(halted=True, halt_reason="recording_failure")
            try:
                self.helper.atomic_write_json(self.budget_file, self.state)
            except Exception:
                pass
            raise ProxyRejected("recording_failure", 503) from None

    def _settle(self, reason, write, receipt=None):
        if self.spend_policy is not None:
            reserved = money(self.state["pending_max_cost_usd"], allow_zero=True)
            cost = receipt.get("cost") if receipt is not None else None
            if cost is None:
                charged = reserved
                reason = reason or "cost_unavailable"
            else:
                charged = money(cost, allow_zero=True)
                if charged > reserved:
                    reason = "reported_cost_exceeds_reservation"
            accounted = money(self.state["accounted_cost_usd"], allow_zero=True) + charged
            self.state.update(accounted_cost_usd=str(accounted), pending_max_cost_usd="0")
        exhausted = self.state["reserved_requests"] >= self.request_limit
        if self._is_sealed() and not reason:
            reason = "authorized_trial_finished"
        self.state.update(pending_request=None, halted=bool(reason) or exhausted,
                          halt_reason=reason or ("request_limit_reached" if exhausted else None))
        write(self.helper.atomic_write_json, self.budget_file, self.state)
        # An external sealer can revoke admission while the owner commits JSON.
        # The independent marker wins that race without altering the counters.
        if self._is_sealed() and not self.state["halted"]:
            self.state.update(halted=True, halt_reason="authorized_trial_finished")
            write(self.helper.atomic_write_json, self.budget_file, self.state)

    def _timing(self, run, started, upstream_ms, audit_ns):
        self.helper.atomic_write_json(run / "timing.json", {
            "upstream_wall_ms": upstream_ms, "audit_write_wall_ms": audit_ns / 1_000_000,
            "proxy_wall_ms": (time.perf_counter_ns() - started) / 1_000_000,
            "boundary": "before_timing_file_write_budget_finalization_and_local_http_delivery",
        })

    def _safe_headers(self, headers):
        return {key: value for key, value in self.helper.safe_response_headers(headers).items()
                if isinstance(value, str) and self.api_key not in value and "\r" not in value and "\n" not in value}

    def _label(self, value):
        if isinstance(value, str) and self.api_key not in value and re.fullmatch(r"[A-Za-z0-9._:/-]{1,200}", value):
            return value
        return None

    def _numeric(self, value):
        if type(value) in (int, float):
            return value if math.isfinite(value) and value >= 0 else None
        if isinstance(value, dict):
            return {key: parsed for key, item in value.items()
                    if isinstance(key, str) and self.api_key not in key
                    and re.fullmatch(r"[A-Za-z0-9_]{1,80}", key)
                    and (parsed := self._numeric(item)) is not None}
        return None

    @staticmethod
    def _finish(data):
        if not isinstance(data, dict) or not isinstance(data.get("choices"), list) or not data["choices"]:
            raise ValueError("Missing choices")
        choice = data["choices"][0]
        if not isinstance(choice, dict) or not isinstance(choice.get("message"), dict):
            raise ValueError("Missing assistant message")
        message = choice["message"]
        if message.get("role") != "assistant":
            raise ValueError("Unexpected role")
        finish = choice.get("finish_reason")
        if finish == "tool_calls":
            calls = message.get("tool_calls")
            if not isinstance(calls, list) or not calls:
                raise ValueError("Missing tool calls")
            for call in calls:
                function = call.get("function") if isinstance(call, dict) else None
                if (not isinstance(function, dict) or call.get("type") != "function"
                        or not isinstance(call.get("id"), str) or not call["id"]
                        or not isinstance(function.get("name"), str) or not function["name"]
                        or not isinstance(function.get("arguments"), str)
                        or not isinstance(json.loads(function["arguments"]), dict)):
                    raise ValueError("Malformed tool call")
        elif finish == "stop" and (not isinstance(message.get("content"), str) or not message["content"].strip()):
            raise ValueError("Empty final content")
        return finish


def make_server(provider, port):
    class Handler(BaseHTTPRequestHandler):
        def log_message(self, _format, *_arguments):
            pass

        def reply(self, status, body, content_type="application/json; charset=utf-8"):
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            if self.path != "/health":
                self.reply(404, b'{"error":{"code":"unknown_route"}}')
                return
            self.reply(200, json.dumps(provider.health()).encode("utf-8"))

        def do_POST(self):
            if self.path != "/v1/chat/completions":
                self.reply(404, b'{"error":{"code":"unknown_route"}}')
                return
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if not 0 < size <= MAX_REQUEST_BYTES:
                    raise ProxyRejected("invalid_request_size")
                payload = json.loads(self.rfile.read(size).decode("utf-8"))
                status, headers, raw = provider.complete(payload)
                content_type = next((value for key, value in headers.items()
                                     if key.casefold() == "content-type"), "application/json")
                self.reply(status, raw, content_type)
            except ProxyRejected as failure:
                self.reply(failure.status, json.dumps({"error": {"code": failure.code}}).encode("utf-8"))
            except (ValueError, TypeError, UnicodeError):
                self.reply(400, b'{"error":{"code":"invalid_request"}}')
            except (BrokenPipeError, ConnectionResetError):
                pass

    return ThreadingHTTPServer(("127.0.0.1", port), Handler)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--audit-helper", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--budget-file", type=Path, required=True)
    parser.add_argument("--spend-limit-usd", required=True)
    parser.add_argument("--input-price-per-million", required=True)
    parser.add_argument("--output-price-per-million", required=True)
    parser.add_argument("--proxy-uri", required=True)
    parser.add_argument("--port", type=int, default=8877)
    parser.add_argument("--request-limit", type=int, default=REQUEST_LIMIT)
    parser.add_argument("--reasoning-effort", choices=("none", "high", "xhigh"), default="none")
    args = parser.parse_args()
    if not 1024 <= args.port <= 65535:
        parser.error("Port must be between 1024 and 65535")
    if args.request_limit <= 0:
        parser.error("Request limit must be a positive integer")
    helper = RoutedAuditHelper(load_helper(args.audit_helper), args.proxy_uri)
    provider = RecordingProvider(helper, args.output, args.budget_file,
                                 spend_limit_usd=args.spend_limit_usd,
                                 input_price_per_million=args.input_price_per_million,
                                 output_price_per_million=args.output_price_per_million,
                                 request_limit=args.request_limit, reasoning_effort=args.reasoning_effort)
    try:
        server = make_server(provider, args.port)
        try:
            server.serve_forever(poll_interval=0.1)
        finally:
            server.server_close()
    finally:
        provider.close()


if __name__ == "__main__":
    main()

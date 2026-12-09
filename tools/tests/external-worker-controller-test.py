"""Offline contract and owned-process tests for the external Codex controller."""

from decimal import Decimal
import hashlib
import http.server
import json
import os
from pathlib import Path
import queue
import sys
import tempfile
import threading
import time
from types import SimpleNamespace
import unittest
from unittest import mock


PILOT = Path(__file__).resolve().parents[1] / "worker-pilot"
sys.path.insert(0, str(PILOT))
import codex_appserver as transport
import external_codex_worker as controller


def tool_call(identity="sdk-1", name="read_file", arguments=None):
    return {"id": identity, "method": "item/tool/call", "params": {"threadId": "thread", "turnId": "turn",
            "callId": identity + "-call", "namespace": None, "tool": name,
            "arguments": {"value": "Пример"} if arguments is None else arguments}}


def completed(status="completed"):
    return {"method": "turn/completed", "params": {"threadId": "thread", "turn": {"id": "turn", "status": status}}}


def final_events(text="Готово"):
    return [{"method": "item/completed", "params": {"threadId": "thread", "turnId": "turn",
            "item": {"id": "answer", "type": "agentMessage", "text": text}}},
            {"method": "thread/tokenUsage/updated", "params": {"threadId": "thread", "turnId": "turn",
             "tokenUsage": {"total": {"inputTokens": 10, "outputTokens": 3, "totalTokens": 13}}}}, completed()]


class Fixture:
    def __init__(self, root, *, max_steps=4, control=False, initial=None, after_reply=None):
        self.root = root
        (root / "codex.exe").write_bytes(b"offline fixture")
        (root / "home").mkdir()
        (root / "job").mkdir()
        self.value = {"schema_version": 1, "protocol_version": 1,
            "endpoint": "http://127.0.0.1:8766/worker/11111111-1111-4111-8111-111111111111/22222222-2222-4222-8222-222222222222/mcp",
            "capability": "a" * 64, "job_id": "11111111-1111-4111-8111-111111111111", "attempt": 1,
            "lease_id": "22222222-2222-4222-8222-222222222222", "specification_sha256": "1" * 64,
            "catalog_sha256": "2" * 64, "deadline_epoch_ms": time.time_ns() // 1_000_000 + 30_000,
            "max_steps": max_steps, "timeout_ms": 10_000, "controller": {"kind": "codex-app-server",
            "codex_executable": str(root / "codex.exe"), "codex_home": str(root / "home"),
            "working_directory": str(root / "job"), "output_directory": str(root / "job/controller"),
            "model": "fixture-model", "reasoning_effort": "low", "network_route": "system-proxy",
            "proxy_uri": "http://127.0.0.1:10809", "controller_sha256": hashlib.sha256(Path(controller.__file__).read_bytes()).hexdigest(),
            "profile_manifest_sha256": "4" * 64}}
        self.catalog = {key: self.value[key] for key in ("protocol_version", "job_id", "attempt", "lease_id",
            "specification_sha256", "deadline_epoch_ms", "max_steps", "timeout_ms")}
        self.catalog.update({"host_build": "fixture", "prepared_messages": [{"role": "SYSTEM", "content": "Assigned tools only."},
            {"role": "USER", "content": "Прочитать пример."}], "tools": [{"name": "read_file", "description": "Read a fixture",
            "input_schema": {"type": "object", "properties": {"value": {"type": "string"}}, "required": ["value"]},
            "annotations": None, "returns_control": control}]})
        self.log = []
        self.initial = [tool_call()] if initial is None else initial
        self.after_reply = final_events() if after_reply is None else after_reply
        self.after_interrupt = []
        self.servers = []
        self.settings = {}
        self.result_text = '{"ok":true,"code":"OK","message":"Прочитано","data":{"число":0.10000000000000000001,"путь":"<Пример>&"}}'
        self.disposition = "RETURN_CONTROL" if control else "CONTINUE"
        self.host = FakeHost(self)

    def bootstrap(self):
        self.host.catalog_text = controller.json_text(self.catalog)
        self.value["catalog_sha256"] = controller.digest(self.host.catalog_text)
        return controller.Bootstrap(self.value, controller.__file__)

    def server_factory(self, command, cwd, output, environment, **kwargs):
        server = FakeServer(self, len(self.servers), command, environment, kwargs)
        self.servers.append(server)
        return server

    def run(self, **kwargs):
        worker = controller.ExternalCodexWorker(self.bootstrap(), host=self.host, server_factory=self.server_factory, **kwargs)
        return worker, worker.run()


class FakeHost:
    def __init__(self, fixture):
        self.fixture = fixture
        self.catalog_text = None
        self.dispatches = []
        self.operations = []
        self.saved = {}
        self.finalizations = []
        self.uncertain = None
        self.busy = 0
        self.delay = 0
        self.closed = threading.Event()
        self.mutate_receipt = None
        self.missing_code = "WORKER_CALL_NOT_FOUND"
        self.drop_finalize = False
        self.running_polls = 0

    def initialize(self):
        self.fixture.log.append("host-initialize")

    def close(self):
        self.closed.set()

    def tool(self, name, arguments):
        self.fixture.log.append(name + ":" + arguments.get("action", ""))
        if name == "worker_catalog":
            return {"protocol_version": 1, "catalog_sha256": self.fixture.value["catalog_sha256"], "catalog_json": self.catalog_text}
        if name == "worker_finalize":
            self.finalizations.append(controller.json_text(arguments))
            if self.drop_finalize and len(self.finalizations) == 1:
                raise controller.TransportUncertain("LOST_ACK")
            self.fixture.log.append("finalize-ack")
            return {"protocol_version": 1, "finalization_id": arguments["finalization_id"], "state": "ACKNOWLEDGED"}
        self.operations.append(controller.json_text(arguments))
        call_id = arguments["call_id"]
        if arguments["action"] == "dispatch":
            self.dispatches.append(controller.json_text(arguments))
            if self.busy:
                self.busy -= 1
                raise controller.ServiceFailure("BUSY")
            if self.uncertain == "before":
                self.uncertain = None
                raise controller.TransportUncertain("LOST_DISPATCH")
            self.saved[call_id] = arguments
            if self.uncertain == "after":
                self.uncertain = None
                raise controller.TransportUncertain("LOST_DISPATCH")
        elif call_id not in self.saved:
            raise controller.ServiceFailure(self.missing_code)
        if self.delay:
            self.closed.wait(self.delay)
        original = self.saved[call_id]
        result = {"protocol_version": 1, "call_id": call_id, "request_sha256": controller.canonical_request_hash(original),
                  "state": "SETTLED", "model_result_text": self.fixture.result_text,
                  "tool_result": controller.strict_json(self.fixture.result_text),
                  "result_sha256": controller.digest(self.fixture.result_text), "disposition": self.fixture.disposition}
        if self.running_polls:
            self.running_polls -= 1
            return {key: result[key] for key in ("protocol_version", "call_id", "request_sha256")} | {"state": "RUNNING"}
        if self.mutate_receipt is not None:
            self.mutate_receipt(result)
        return result


class FakeServer:
    def __init__(self, fixture, index, command, environment, options):
        self.fixture = fixture
        self.index = index
        self.command = command
        self.environment = environment
        self.options = options
        self.events = queue.Queue()
        self.sent = []
        self.requests = []
        self.closed = False

    def request(self, method, params, **kwargs):
        self.fixture.log.append(method)
        self.requests.append((method, params))
        if kwargs.get("check") is not None:
            kwargs["check"]()
        if method == "initialize":
            return {}
        if method == "config/read":
            if self.index == 0:
                return {"config": {"mcp_servers": {"private": {"enabled": True}}}}
            config = {"mcp_servers": {"private": {"enabled": False}},
                      "features": {name: False for name in controller.CONFIG_FEATURES}}
            config.update(self.fixture.settings.get("config", {}))
            return {"config": config}
        if method == "account/read":
            return {"account": {"type": self.fixture.settings.get("account", "chatgpt")}}
        if method == "experimentalFeature/list":
            pages = self.fixture.settings.get("feature_pages")
            if pages is not None:
                return pages[params.get("cursor")]
            flags = {name: False for name in transport.DISABLED_FEATURES}
            flags["code_mode_host"] = True
            flags.update(self.fixture.settings.get("flags", {}))
            return {"data": [{"name": key, "enabled": value} for key, value in flags.items()]}
        if method == "thread/start":
            return {"thread": {"id": "thread"}}
        if method == "mcpServerStatus/list":
            return self.fixture.settings.get("runtime", {"data": [{"runtimeStatus": "disabled", "tools": {}}]})
        if method == "turn/start":
            for event in self.fixture.initial:
                self.events.put(event)
            return {"turn": {"id": "turn"}}
        raise AssertionError(method)

    def send(self, message, **kwargs):
        self.sent.append(message)
        if message.get("method") == "turn/interrupt":
            self.fixture.log.append("interrupt-sent")
            for event in self.fixture.after_interrupt:
                self.events.put(event)
            self.events.put({"id": "controller-interrupt", "result": {}})
            self.events.put(completed("interrupted"))
        elif "result" in message:
            stopped = "TOOL_NOT_EXECUTED" in message["result"]["contentItems"][0]["text"]
            self.fixture.log.append("stopped-reply" if stopped else "ordinary-reply")
            if not stopped:
                for event in self.fixture.after_reply:
                    self.events.put(event)

    def next_event(self, timeout):
        try:
            return self.events.get(timeout=timeout)
        except queue.Empty:
            raise TimeoutError() from None

    def close(self):
        self.fixture.log.append("close-probe" if self.index == 0 else "close-session")
        self.closed = True
        return {"pid": 100 + self.index, "process_started_at": 1.0, "exit_code": 0, "forced": False,
                "reader_stopped": True, "writer_stopped": True, "stderr_stopped": True,
                "tracker_stopped": True, "remaining_child_pids": []}


class ControllerContractTests(unittest.TestCase):
    def feature_flags(self):
        return [{"name": name, "enabled": False} for name in transport.DISABLED_FEATURES] + [{"name": "code_mode_host", "enabled": True}]

    def test_authentic_201_feature_pagination_is_complete_before_inference(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory), initial=final_events())
            disabled = [{"name": name, "enabled": False} for name in transport.DISABLED_FEATURES]
            filler = [{"name": "fixture_feature_" + str(index), "enabled": False} for index in range(200 - len(disabled))]
            data = disabled + filler
            fixture.settings["feature_pages"] = {
                None: {"data": data[:100], "nextCursor": "100"},
                "100": {"data": data[100:], "nextCursor": "200"},
                "200": {"data": [{"name": "code_mode_host", "enabled": True}], "nextCursor": None}}
            _, result = fixture.run()
            self.assertIsNone(result["failure_code"], result)
            requests = [params for method, params in fixture.servers[1].requests if method == "experimentalFeature/list"]
            self.assertEqual([{"limit": 100}, {"limit": 100, "cursor": "100"}, {"limit": 100, "cursor": "200"}], requests)
            self.assertLess(max(index for index, method in enumerate(fixture.log) if method == "experimentalFeature/list"), fixture.log.index("turn/start"))

    def test_late_feature_page_cannot_enable_a_forbidden_feature(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            first = [item for item in self.feature_flags() if item["name"] != "shell_tool"]
            fixture.settings["feature_pages"] = {None: {"data": first, "nextCursor": "late"},
                "late": {"data": [{"name": "shell_tool", "enabled": True}]}}
            _, result = fixture.run()
            self.assertEqual("UNVERIFIED_CODEX_FEATURE_POLICY", result["failure_code"])
            self.assertNotIn("turn/start", fixture.log)

    def test_duplicate_feature_names_are_rejected_within_and_across_pages(self):
        for across_pages in [False, True]:
            with self.subTest(across_pages=across_pages), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory))
                duplicate = {"name": "shell_tool", "enabled": False}
                fixture.settings["feature_pages"] = {None: {"data": self.feature_flags(), "nextCursor": "next"}, "next": {"data": [duplicate]}} \
                    if across_pages else {None: {"data": self.feature_flags() + [duplicate]}}
                _, result = fixture.run()
                self.assertEqual("DUPLICATE_FEATURE_NAME", result["failure_code"])
                self.assertNotIn("turn/start", fixture.log)

    def test_malformed_feature_pages_and_cursors_fail_before_inference(self):
        malformed = [({"data": {}}, "INVALID_FEATURE_PAGE"),
                     ({"data": [{"name": "shell_tool", "enabled": 1}]}, "INVALID_FEATURE_ENTRY"),
                     ({"data": [{"name": "", "enabled": False}]}, "INVALID_FEATURE_ENTRY"),
                     ({"data": self.feature_flags(), "nextCursor": 100}, "INVALID_FEATURE_CURSOR")]
        for page, code in malformed:
            with self.subTest(code=code), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory))
                fixture.settings["feature_pages"] = {None: page}
                _, result = fixture.run()
                self.assertEqual(code, result["failure_code"])
                self.assertNotIn("turn/start", fixture.log)

    def test_feature_cursor_cycle_is_rejected_before_another_page(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.settings["feature_pages"] = {None: {"data": self.feature_flags(), "nextCursor": "next"},
                "next": {"data": [], "nextCursor": "next"}}
            _, result = fixture.run()
            self.assertEqual("FEATURE_CURSOR_CYCLE", result["failure_code"])
            self.assertEqual(2, fixture.log.count("experimentalFeature/list"))
            self.assertNotIn("turn/start", fixture.log)

    def test_feature_page_and_feature_count_bounds_are_enforced(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            pages = {None: {"data": self.feature_flags(), "nextCursor": "1"}}
            pages.update({str(index): {"data": [], "nextCursor": str(index + 1)} for index in range(1, 32)})
            fixture.settings["feature_pages"] = pages
            _, result = fixture.run()
            self.assertEqual("FEATURE_PAGE_LIMIT", result["failure_code"])
            self.assertEqual(32, fixture.log.count("experimentalFeature/list"))
            self.assertNotIn("turn/start", fixture.log)
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.settings["feature_pages"] = {None: {"data": [{"name": "feature_" + str(index), "enabled": False} for index in range(4097)]}}
            _, result = fixture.run()
            self.assertEqual("FEATURE_COUNT_LIMIT", result["failure_code"])
            self.assertNotIn("turn/start", fixture.log)

    def test_missing_psutil_is_a_typed_runtime_failure_before_any_sdk_process(self):
        original_import = __import__

        def without_psutil(name, *arguments, **keywords):
            if name == "psutil":
                raise ModuleNotFoundError("private interpreter dependency detail")
            return original_import(name, *arguments, **keywords)

        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            with mock.patch("builtins.__import__", side_effect=without_psutil):
                _, result = fixture.run()
            self.assertEqual("PYTHON_PSUTIL_UNAVAILABLE", result["failure_code"])
            self.assertTrue(result["finalize_acknowledged"])
            self.assertEqual([], result["cleanup"])
            self.assertEqual([], fixture.servers)
            journal = (fixture.root / "job/controller/controller-journal.ndjson").read_text(encoding="utf-8")
            self.assertIn('"event":"runtime_preflight_failed"', journal)
            self.assertIn('"dependency":"psutil"', journal)
            self.assertNotIn("private interpreter dependency detail", journal)

    def test_unusable_psutil_is_a_typed_runtime_failure_before_any_sdk_process(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            unavailable = SimpleNamespace(Process=mock.Mock(side_effect=OSError("private native extension detail")))
            with mock.patch.dict(sys.modules, {"psutil": unavailable}):
                _, result = fixture.run()
            self.assertEqual("PYTHON_PSUTIL_UNAVAILABLE", result["failure_code"])
            self.assertEqual([], fixture.servers)
            self.assertEqual(0, result["model_steps"])

    def test_normal_exact_unicode_decimal_result_and_ack_before_close(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            worker, result = fixture.run()
            self.assertTrue(result["finalize_acknowledged"])
            self.assertIsNone(result["failure_code"])
            self.assertEqual(2, result["model_steps"])
            sent = [message for message in fixture.servers[1].sent if "result" in message]
            self.assertEqual(fixture.result_text, sent[0]["result"]["contentItems"][0]["text"])
            self.assertTrue(sent[0]["result"]["success"])
            self.assertLess(fixture.log.index("finalize-ack"), fixture.log.index("close-session"))
            final = controller.strict_json(fixture.host.finalizations[0])
            self.assertEqual("reported_at_close", final["accounting_receipt"]["usage_status"])
            self.assertEqual("unavailable", final["accounting_receipt"]["cost_status"])
            self.assertEqual("host", final["execution_receipt"]["profile_manifest_authority"])
            self.assertEqual("fixture-model", final["execution_receipt"]["model"])

    def test_cache_and_reasoning_counters_survive_the_normal_finalization(self):
        events = final_events()
        events[-2]["params"]["tokenUsage"]["total"].update(cachedInputTokens=7, cacheWriteInputTokens=2, reasoningOutputTokens=2)
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory), after_reply=events)
            _, result = fixture.run()
            self.assertIsNone(result["failure_code"])
            final = controller.strict_json(fixture.host.finalizations[0])
            receipt = final["accounting_receipt"]
            self.assertEqual("reported_at_close", receipt["usage_status"])
            self.assertEqual({"inputTokens": 10, "outputTokens": 3, "totalTokens": 13,
                              "cachedInputTokens": 7, "cacheWriteInputTokens": 2, "reasoningOutputTokens": 2}, receipt["reported_usage"])

    def test_invalid_optional_usage_counters_cannot_be_reported_as_valid(self):
        for name, value in (("cachedInputTokens", -1), ("cachedInputTokens", 11),
                            ("cachedInputTokens", True), ("reasoningOutputTokens", 4), ("cacheWriteInputTokens", 11)):
            with self.subTest(name=name, value=value), tempfile.TemporaryDirectory() as directory:
                events = final_events()
                events[-2]["params"]["tokenUsage"]["total"][name] = value
                fixture = Fixture(Path(directory), after_reply=events)
                fixture.run()
                final = controller.strict_json(fixture.host.finalizations[0])
                self.assertEqual("invalid", final["accounting_receipt"]["usage_status"])

    def test_raw_usage_is_retained_before_rejecting_invalid_cache_partitions(self):
        events = final_events()
        events[-2]["params"]["tokenUsage"]["total"].update(cachedInputTokens=7, cacheWriteInputTokens=4)
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory), after_reply=events)
            fixture.run()
            final = controller.strict_json(fixture.host.finalizations[0])
            self.assertEqual("invalid", final["accounting_receipt"]["usage_status"])
            records = [controller.strict_json(line) for line in
                       (fixture.root / "job/controller/controller-journal.ndjson").read_text(encoding="utf-8").splitlines()]
            observed = [record for record in records if record["event"] == "model_usage_observed"]
            self.assertEqual(1, len(observed))
            self.assertEqual(events[-2]["params"], observed[0]["parameters"])

    def test_canonical_hash_uses_gson_html_escaping_utf16_sort_and_decimal_lexeme(self):
        dispatch = {"protocol_version": 1, "action": "dispatch", "z": Decimal("0.100"), "arguments": {"a": "<>&='\u2028\u2029"}}
        expected = '{"arguments":{"a":"\\u003c\\u003e\\u0026\\u003d\\u0027\\u2028\\u2029"},"z":0.100}'
        self.assertEqual(controller.digest(expected), controller.canonical_request_hash(dispatch))

    def test_canonical_hash_omits_gson_object_nulls_and_preserves_array_nulls(self):
        dispatch = {"protocol_version": 1, "action": "dispatch", "arguments": {"omitted": None,
                    "nested": {"omitted": None, "array": [None, {"omitted": None}]}}, "catalog_sha256": "hash"}
        expected = '{"arguments":{"nested":{"array":[null,{}]}},"catalog_sha256":"hash"}'
        self.assertEqual(controller.digest(expected), controller.canonical_request_hash(dispatch))

    def test_catalog_is_verified_before_model_start(self):
        for mutation, expected in [
            (lambda f: f.catalog.update({"attempt": 2}), "CATALOG_IDENTITY_MISMATCH"),
            (lambda f: f.catalog["prepared_messages"][0].update({"content": "a" * 64}), "CAPABILITY_IN_MODEL_TEXT"),
            (lambda f: f.catalog["tools"].append(f.catalog["tools"][0]), "INVALID_ASSIGNED_TOOL")]:
            with self.subTest(expected=expected), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory))
                mutation(fixture)
                _, result = fixture.run()
                self.assertEqual(expected, result["failure_code"])
                self.assertFalse(fixture.servers)
                self.assertFalse(fixture.host.dispatches)

    def test_catalog_digest_is_exact_utf8_text(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            bootstrap = fixture.bootstrap()
            fixture.host.catalog_text += " "
            worker = controller.ExternalCodexWorker(bootstrap, host=fixture.host, server_factory=fixture.server_factory)
            self.assertEqual("CATALOG_HASH_MISMATCH", worker.run()["failure_code"])
            self.assertFalse(fixture.servers)

    def test_inherited_features_auth_config_and_runtime_refused_before_inference(self):
        settings = [{"account": "apiKey"}, {"flags": {"shell_tool": True}},
                    {"config": {"mcp_servers": {"private": {"enabled": True}}}},
                    {"config": {"features": {"remote_plugin": True}}},
                    {"runtime": {"data": [], "nextCursor": "uninspected"}},
                    {"runtime": {"data": [{"runtimeStatus": "ready", "tools": {}}]}}]
        for setting in settings:
            with self.subTest(setting=setting), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory))
                fixture.settings = setting
                _, result = fixture.run()
                self.assertIsNotNone(result["failure_code"])
                self.assertNotIn("turn/start", fixture.log)
                self.assertFalse(fixture.host.dispatches)

    def test_startup_uses_only_host_dynamic_definitions_and_protected_profile(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory), initial=final_events())
            _, result = fixture.run()
            self.assertTrue(result["finalize_acknowledged"])
            server = fixture.servers[1]
            self.assertIn('mcp_servers={"private"={enabled=false}}', server.command)
            for feature in transport.DISABLED_FEATURES + controller.CONFIG_FEATURES:
                self.assertIn("features." + feature + "=false", server.command)
            thread = next(params for method, params in server.requests if method == "thread/start")
            self.assertEqual([{"type": "function", "name": "read_file", "description": "Read a fixture",
                               "inputSchema": fixture.catalog["tools"][0]["input_schema"]}], thread["dynamicTools"])
            self.assertEqual("read-only", thread["sandbox"])
            self.assertEqual("never", thread["approvalPolicy"])
            self.assertFalse(thread["allowProviderModelFallback"])
            self.assertFalse(server.options["record_payloads"])
            self.assertEqual(str(fixture.root / "home"), server.environment["CODEX_HOME"])

    def test_lost_dispatch_response_polls_same_id_without_second_dispatch(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.host.uncertain = "after"
            _, result = fixture.run()
            self.assertTrue(result["finalize_acknowledged"])
            self.assertEqual(1, len(fixture.host.dispatches))
            self.assertEqual(["dispatch", "result"], [controller.strict_json(item)["action"] for item in fixture.host.operations])

    def test_missing_after_lost_response_replays_exact_saved_dispatch(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.host.uncertain = "before"
            _, result = fixture.run()
            self.assertTrue(result["finalize_acknowledged"])
            self.assertEqual(2, len(fixture.host.dispatches))
            self.assertEqual(fixture.host.dispatches[0], fixture.host.dispatches[1])
            self.assertEqual(["dispatch", "result", "dispatch"],
                             [controller.strict_json(item)["action"] for item in fixture.host.operations])

    def test_other_missing_error_never_replays(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.host.uncertain = "before"
            fixture.host.missing_code = "NOT_FOUND"
            _, result = fixture.run()
            self.assertEqual("NOT_FOUND", result["failure_code"])
            self.assertEqual(1, len(fixture.host.dispatches))

    def test_busy_preserves_sequence_and_serial_dispatch(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.host.busy = 1
            _, result = fixture.run()
            self.assertEqual(2, result["model_steps"])
            self.assertEqual(fixture.host.dispatches[0], fixture.host.dispatches[1])

    def test_running_receipts_poll_the_same_call_and_preserve_decimal_arguments(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory), initial=[tool_call(arguments={"value": Decimal("0.10000000000000000001"), "optional": None})])
            fixture.host.running_polls = 2
            _, result = fixture.run()
            self.assertIsNone(result["failure_code"])
            self.assertEqual(1, len(fixture.host.dispatches))
            self.assertIn('0.10000000000000000001', fixture.host.dispatches[0])
            self.assertEqual(["dispatch", "result", "result"],
                             [controller.strict_json(item)["action"] for item in fixture.host.operations])

    def test_malformed_usage_is_reported_invalid_without_invented_costs(self):
        with tempfile.TemporaryDirectory() as directory:
            events = final_events()
            events[1]["params"]["tokenUsage"] = None
            fixture = Fixture(Path(directory), initial=events)
            _, result = fixture.run()
            self.assertIsNone(result["failure_code"])
            receipt = controller.strict_json(fixture.host.finalizations[0])["accounting_receipt"]
            self.assertEqual("invalid", receipt["usage_status"])
            self.assertEqual("unavailable", receipt["cost_status"])

    def test_normal_tool_error_continues_and_reaches_model_final(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.result_text = '{"ok":false,"code":"READ_FAILED","message":"Нет файла","data":{}}'
            _, result = fixture.run()
            self.assertEqual("model_final", result["termination_reason"])
            reply = next(message for message in fixture.servers[1].sent if "result" in message)
            self.assertFalse(reply["result"]["success"])

    def test_tool_results_preserve_all_json_element_data_types(self):
        values = ["  1 | Пример строки\n  2 | Exact source", None,
                  ["Пример", None, {"value": Decimal("0.10000000000000000001")}],
                  True, False, 42, Decimal("0.10000000000000000001")]
        for data in values:
            with self.subTest(data=data), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory))
                fixture.result_text = controller.json_text({"ok": True, "code": "OK", "message": "Tool completed", "data": data})
                _, result = fixture.run()
                self.assertIsNone(result["failure_code"], result)
                self.assertEqual("model_final", result["termination_reason"])
                reply = next(message for message in fixture.servers[1].sent if "result" in message)
                self.assertTrue(reply["result"]["success"])
                self.assertEqual(fixture.result_text, reply["result"]["contentItems"][0]["text"])

    def test_ordinary_failure_and_control_preserve_null_or_primitive_data(self):
        outcomes = [(False, False, None, "CONTINUE", "model_final"),
                    (True, True, "Architect question", "RETURN_CONTROL", "returned_control"),
                    (True, False, None, "STOP_ERROR", "failed")]
        for control, ok, data, disposition, reason in outcomes:
            with self.subTest(disposition=disposition), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory), control=control)
                fixture.result_text = controller.json_text({"ok": ok, "code": "RETURN_CONTROL" if control else "READ_FAILED",
                                                            "message": "Original outcome", "data": data})
                fixture.disposition = disposition
                _, result = fixture.run()
                self.assertIsNone(result["failure_code"], result)
                self.assertEqual(reason, result["termination_reason"])
                if not control:
                    reply = next(message for message in fixture.servers[1].sent if "result" in message)
                    self.assertFalse(reply["result"]["success"])
                    self.assertEqual(fixture.result_text, reply["result"]["contentItems"][0]["text"])
                else:
                    self.assertNotIn("ordinary-reply", fixture.log)

    def test_polymorphic_data_preserves_required_result_envelope_validation(self):
        mutations = [lambda result: result.pop("data"), lambda result: result.pop("ok"),
                     lambda result: result.update({"ok": 1}), lambda result: result.update({"code": None}),
                     lambda result: result.update({"code": " "}), lambda result: result.update({"message": None}),
                     lambda result: result.update({"message": " "})]
        for mutation in mutations:
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory))
                body = {"ok": True, "code": "OK", "message": "Tool completed", "data": None}
                mutation(body)
                fixture.result_text = controller.json_text(body)
                _, result = fixture.run()
                self.assertEqual("WORKER_RESULT_RECEIPT_MISMATCH", result["failure_code"])
                self.assertNotIn("ordinary-reply", fixture.log)

    def test_successful_control_interrupts_before_pending_reply_and_stops_dependents(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory), control=True, max_steps=1, initial=[tool_call(), tool_call("sdk-2")])
            fixture.after_interrupt = [tool_call("sdk-3")]
            fixture.host.delay = 0.05
            _, result = fixture.run()
            self.assertEqual("COMPLETED", result["candidate_status"])
            self.assertEqual("returned_control", result["termination_reason"])
            self.assertEqual(1, len(fixture.host.dispatches))
            self.assertNotIn("ordinary-reply", fixture.log)
            self.assertEqual(3, fixture.log.count("stopped-reply"))
            self.assertLess(fixture.log.index("interrupt-sent"), fixture.log.index("stopped-reply"))
            self.assertLess(fixture.log.index("stopped-reply"), fixture.log.index("finalize-ack"))

    def test_failed_control_is_failed_and_still_never_resumes(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory), control=True)
            fixture.result_text = '{"ok":false,"code":"INVALID_QUESTION","message":"Invalid","data":{}}'
            fixture.disposition = "STOP_ERROR"
            _, result = fixture.run()
            self.assertEqual("FAILED", result["candidate_status"])
            self.assertEqual("failed", result["termination_reason"])
            self.assertNotIn("ordinary-reply", fixture.log)
            self.assertLess(fixture.log.index("interrupt-sent"), fixture.log.index("stopped-reply"))

    def test_last_allowed_tool_executes_once_then_stops_without_second_inference(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory), max_steps=1)
            _, result = fixture.run()
            self.assertEqual("step_limit", result["termination_reason"])
            self.assertEqual("FAILED", result["candidate_status"])
            self.assertEqual(1, result["model_steps"])
            self.assertEqual(1, len(fixture.host.dispatches))
            self.assertNotIn("ordinary-reply", fixture.log)
            self.assertLess(fixture.log.index("interrupt-sent"), fixture.log.index("stopped-reply"))

    def test_serial_tool_ids_and_step_accounting(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory), max_steps=2, initial=[tool_call(), tool_call("sdk-2")])
            fixture.after_reply = []
            _, result = fixture.run()
            dispatches = [controller.strict_json(item) for item in fixture.host.dispatches]
            self.assertEqual(["call-1", "call-2"], [item["call_id"] for item in dispatches])
            self.assertEqual([1, 2], [item["call_sequence"] for item in dispatches])
            self.assertEqual(2, result["model_steps"])
            self.assertEqual("step_limit", result["termination_reason"])

    def test_invalid_sdk_operation_identity_namespace_and_repeated_call_refused(self):
        events = [
            {"method": "item/started", "params": {"threadId": "thread", "turnId": "turn", "item": {"type": "commandExecution"}}},
            {"method": "hook/started", "params": {}},
            {"method": "mcpServer/startupStatus/updated", "params": {"status": "starting"}},
            {"method": "item/started", "params": {"threadId": "other", "turnId": "turn", "item": {"type": "reasoning"}}},
            {"id": "unexpected", "method": "approval/request", "params": {}}]
        bad_namespace = tool_call()
        bad_namespace["params"]["namespace"] = "outside"
        events.append(bad_namespace)
        for event in events:
            with self.subTest(event=event), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory), initial=[event])
                _, result = fixture.run()
                self.assertIsNotNone(result["failure_code"])
                self.assertFalse(fixture.host.dispatches)

    def test_result_receipt_mismatch_and_oversize_preserve_host_authority(self):
        mutations = [lambda value: value.update({"request_sha256": "0" * 64}),
                     lambda value: value.update({"result_sha256": "0" * 64}),
                     lambda value: value["tool_result"].update({"message": "changed"})]
        for mutation in mutations:
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory))
                fixture.host.mutate_receipt = mutation
                _, result = fixture.run()
                self.assertIsNotNone(result["failure_code"])
                self.assertTrue(result["state_verification_required"])
                self.assertNotIn("ordinary-reply", fixture.log)
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.result_text = controller.json_text({"ok": True, "code": "OK", "message": "large",
                                                       "data": {"text": "я" * transport.CodexAppServer.MAX_MESSAGE}})
            _, result = fixture.run()
            self.assertEqual("RESULT_TOO_LARGE", result["failure_code"])
            self.assertTrue(result["state_verification_required"])
            self.assertNotIn("ordinary-reply", fixture.log)

    def test_capability_never_reaches_process_prompts_journal_or_stdout(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            with mock.patch.dict(os.environ, {"INHERITED_SECRET": fixture.value["capability"]}):
                _, result = fixture.run()
            text = "".join(path.read_text(encoding="utf-8") for path in (fixture.root / "job/controller").glob("*.*"))
            self.assertNotIn(fixture.value["capability"], text)
            for server in fixture.servers:
                self.assertNotIn(fixture.value["capability"], controller.json_text(server.environment))
                self.assertNotIn(fixture.value["capability"], controller.json_text(server.requests))
            self.assertTrue(result["finalize_acknowledged"])

    def test_capability_in_host_result_fails_without_model_reply(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.result_text = controller.json_text({"ok": True, "code": "OK", "message": fixture.value["capability"], "data": {}})
            _, result = fixture.run()
            self.assertEqual("CAPABILITY_IN_MODEL_TEXT", result["failure_code"])
            self.assertNotIn("ordinary-reply", fixture.log)

    def test_lost_finalize_ack_retries_identical_payload_before_close(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.host.drop_finalize = True
            _, result = fixture.run()
            self.assertTrue(result["finalize_acknowledged"])
            self.assertEqual(2, len(fixture.host.finalizations))
            self.assertEqual(fixture.host.finalizations[0], fixture.host.finalizations[1])
            self.assertLess(fixture.log.index("finalize-ack"), fixture.log.index("close-session"))

    def test_cancellation_during_native_call_drains_http_and_stops_sdk(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            cancellation = threading.Event()
            fixture.host.delay = 2
            timer = threading.Timer(0.06, cancellation.set)
            timer.start()
            try:
                worker, result = fixture.run(cancellation=cancellation)
            finally:
                timer.cancel()
            self.assertEqual("cancelled", result["termination_reason"])
            self.assertIsNone(worker.model_task)
            self.assertNotIn("ordinary-reply", fixture.log)
            self.assertTrue(all(server.closed for server in fixture.servers))

    def test_timeout_during_native_call_is_reported_and_cleanup_is_bounded(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            fixture.host.delay = 2
            bootstrap = fixture.bootstrap()
            bootstrap.deadline = time.monotonic() + 0.06
            worker = controller.ExternalCodexWorker(bootstrap, host=fixture.host, server_factory=fixture.server_factory)
            started = time.monotonic()
            result = worker.run()
            self.assertEqual("timed_out", result["termination_reason"])
            self.assertLess(time.monotonic() - started, 2)
            self.assertIsNone(worker.model_task)

    def test_bootstrap_rejects_wrong_hash_paths_identity_endpoint_and_limits(self):
        mutations = [lambda value: value["controller"].update({"controller_sha256": "0" * 64}),
                     lambda value: value["controller"].update({"profile_manifest_sha256": "bad"}),
                     lambda value: value["controller"].update({"working_directory": "relative"}),
                     lambda value: value.update({"endpoint": value["endpoint"].replace("127.0.0.1", "192.168.1.1")}),
                     lambda value: value.update({"endpoint": value["endpoint"] + "?secret=1"}),
                     lambda value: value.update({"lease_id": "33333333-3333-4333-8333-333333333333"}),
                     lambda value: value.update({"max_steps": 0}), lambda value: value.update({"attempt": True}),
                     lambda value: value.update({"deadline_epoch_ms": 1}),
                     lambda value: value["controller"].update({"output_directory": str(Path(value["controller"]["working_directory"]).parent)})]
        for mutation in mutations:
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory))
                mutation(fixture.value)
                with self.assertRaises(controller.ControllerFailure):
                    fixture.bootstrap()

    def test_duplicate_json_and_nonfinite_numbers_are_refused(self):
        for text in ('{"a":1,"a":2}', '{"a":NaN}', '{broken'):
            with self.subTest(text=text), self.assertRaises(controller.ControllerFailure):
                controller.strict_json(text)


class HttpTransportTests(unittest.TestCase):
    def server(self, fixture, mode="normal"):
        observed = []

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, format, *arguments):
                pass

            def do_POST(self):
                request = controller.strict_json(self.rfile.read(int(self.headers["Content-Length"])).decode("utf-8"))
                observed.append((self.path, dict(self.headers), request))
                method = request["method"]
                if mode == "redirect":
                    self.send_response(307)
                    self.send_header("Location", "http://192.0.2.1/forbidden")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                if method == "notifications/initialized":
                    self.send_response(202)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                if method == "initialize":
                    result = {"protocolVersion": controller.PROTOCOL}
                elif method == "tools/list":
                    result = {"tools": [{"name": name} for name in ("worker_catalog", "worker_call", "worker_finalize")]}
                else:
                    result = {"isError": mode == "service_error", "content": [{"type": "text", "text":
                              '{"ok":false,"code":"BUSY","message":"private body","data":{}}'
                              if mode == "service_error" else '{"ok":true}'}]}
                body = controller.json_text({"jsonrpc": "2.0", "id": request["id"], "result": result}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.send_header("Mcp-Session-Id", "session-fixture" if mode != "session_changed" or method == "initialize" else "other")
                self.end_headers()
                self.wfile.write(body)

        server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        fixture.value["endpoint"] = fixture.value["endpoint"].replace(":8766", ":" + str(server.server_port))
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(thread.join, 2)
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return observed

    def test_scoped_post_bearer_session_protocol_and_no_environment_proxy(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            observed = self.server(fixture)
            client = controller.ScopedMcpClient(fixture.bootstrap())
            with mock.patch.dict(os.environ, {"HTTP_PROXY": "http://192.0.2.1:1", "HTTPS_PROXY": "http://192.0.2.1:1"}):
                client.initialize()
                self.assertEqual({"ok": True}, client.tool("worker_catalog", {}))
            for path, headers, request in observed:
                self.assertEqual(fixture.value["endpoint"].split(":", 2)[2].split("/", 1)[1], path[1:])
                self.assertEqual("Bearer " + fixture.value["capability"], headers["Authorization"])
                if request["method"] != "initialize":
                    self.assertEqual("session-fixture", headers["Mcp-Session-Id"])
                    self.assertEqual(controller.PROTOCOL, headers["MCP-Protocol-Version"])

    def test_redirect_and_changed_session_are_refused(self):
        for mode in ("redirect", "session_changed"):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as directory:
                fixture = Fixture(Path(directory))
                self.server(fixture, mode)
                with self.assertRaises(controller.ControllerFailure):
                    controller.ScopedMcpClient(fixture.bootstrap()).initialize()

    def test_service_error_retains_only_typed_code(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture = Fixture(Path(directory))
            self.server(fixture, "service_error")
            client = controller.ScopedMcpClient(fixture.bootstrap())
            client.initialize()
            with self.assertRaises(controller.ServiceFailure) as caught:
                client.tool("worker_call", {})
            self.assertEqual("BUSY", caught.exception.code)
            self.assertNotIn("private body", str(caught.exception))


FAKE_CODEX = r'''import json,sys
from pathlib import Path
isolated = "--isolated" in sys.argv
def emit(value):
    print(json.dumps(value,ensure_ascii=False),flush=True)
for line in sys.stdin:
    request=json.loads(line)
    if "result" in request:
        text=request["result"]["contentItems"][0]["text"]
        if "TOOL_NOT_EXECUTED" not in text:
            Path("inference_after_tool.marker").write_text("resumed",encoding="utf-8")
            emit({"method":"item/completed","params":{"threadId":"thread","turnId":"turn","item":{"type":"agentMessage","text":"Готово"}}})
            emit({"method":"turn/completed","params":{"threadId":"thread","turn":{"id":"turn","status":"completed"}}})
        continue
    if "id" not in request:
        continue
    method=request["method"]
    if method=="config/read":
        result={"config":{"mcp_servers":{"private":{"enabled":not isolated}},"features":{name:False for name in ["remote_plugin","auth_elicitation","tool_suggest"]}}}
    elif method=="account/read":
        result={"account":{"type":"chatgpt"}}
    elif method=="experimentalFeature/list":
        names=["shell_tool","shell_snapshot","multi_agent","view_image","sleep_tool","apps","memories","hooks","request_permissions_tool"]
        result={"data":[{"name":name,"enabled":False} for name in names]+[{"name":"code_mode_host","enabled":True}]}
    elif method=="thread/start":
        assert [tool["name"] for tool in request["params"]["dynamicTools"]]==["read_file"]
        result={"thread":{"id":"thread"}}
    elif method=="mcpServerStatus/list":
        result={"data":[{"runtimeStatus":"disabled","tools":{}}]}
    elif method=="turn/start":
        # Exercise an SDK tool request arriving before the turn/start response.
        emit({"id":"sdk-real","method":"item/tool/call","params":{"threadId":"thread","turnId":"turn","callId":"real-call","namespace":None,"tool":"read_file","arguments":{"value":0.1}}})
        result={"turn":{"id":"turn"}}
    elif method=="turn/interrupt":
        emit({"id":request["id"],"result":{}})
        emit({"method":"turn/completed","params":{"threadId":"thread","turn":{"id":"turn","status":"interrupted"}}})
        continue
    else:
        result={}
    emit({"id":request["id"],"result":result})
'''


class ProcessControllerIntegrationTests(unittest.TestCase):
    def run_fixture(self, root, max_steps):
        fixture = Fixture(root, max_steps=max_steps)
        script = root / "fake_codex.py"
        script.write_text(FAKE_CODEX, encoding="utf-8")

        def factory(command, cwd, output, environment, **kwargs):
            environment["PYTHONIOENCODING"] = "utf-8"
            isolated = any(value.startswith("mcp_servers=") for value in command)
            actual = [sys.executable, "-B", str(script)] + (["--isolated"] if isolated else [])
            return transport.CodexAppServer(actual, cwd, output, environment, **kwargs)

        worker = controller.ExternalCodexWorker(fixture.bootstrap(), host=fixture.host, server_factory=factory)
        return fixture, worker.run()

    def test_real_stdio_early_tool_request_normal_result_and_eof_cleanup(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture, result = self.run_fixture(Path(directory), 3)
            self.assertIsNone(result["failure_code"], result)
            self.assertTrue(result["finalize_acknowledged"])
            self.assertTrue((fixture.root / "job/inference_after_tool.marker").exists())
            self.assertEqual(2, len(result["cleanup"]))
            for cleanup in result["cleanup"]:
                self.assertTrue(cleanup["reader_stopped"] and cleanup["writer_stopped"]
                                and cleanup["stderr_stopped"] and cleanup["tracker_stopped"])
                self.assertFalse(cleanup["remaining_child_pids"])

    def test_real_stdio_step_limit_never_resumes_the_model_after_settlement(self):
        with tempfile.TemporaryDirectory() as directory:
            fixture, result = self.run_fixture(Path(directory), 1)
            self.assertIsNone(result["failure_code"], result)
            self.assertTrue(result["finalize_acknowledged"])
            self.assertEqual("step_limit", result["termination_reason"])
            self.assertFalse((fixture.root / "job/inference_after_tool.marker").exists())
            self.assertEqual(1, len(fixture.host.dispatches))


class OwnedProcessTests(unittest.TestCase):
    def test_parent_pipe_eof_cancels_and_watcher_settles(self):
        reader, writer = os.pipe()
        cancellation = threading.Event()
        watcher = controller.ParentInputWatch(reader, cancellation)
        watcher.start()
        try:
            self.assertFalse(cancellation.wait(0.08))
            os.close(writer)
            writer = None
            self.assertTrue(cancellation.wait(1))
        finally:
            watcher.close()
            os.close(reader)
            if writer is not None:
                os.close(writer)
        self.assertFalse(watcher.thread.is_alive())

    def test_parent_pipe_watch_stops_without_waiting_for_eof(self):
        reader, writer = os.pipe()
        cancellation = threading.Event()
        watcher = controller.ParentInputWatch(reader, cancellation)
        watcher.start()
        try:
            watcher.close()
            self.assertFalse(cancellation.is_set())
            self.assertFalse(watcher.thread.is_alive())
        finally:
            os.close(reader)
            os.close(writer)

    def client(self, root, script, **kwargs):
        path = root / "fake.py"
        path.write_text(script, encoding="utf-8")
        return transport.CodexAppServer([sys.executable, "-B", str(path)], root, root / "run", os.environ.copy(),
                                        close_timeout=0.15, **kwargs)

    def assert_closed(self, cleanup):
        for name in ("reader_stopped", "writer_stopped", "stderr_stopped", "tracker_stopped"):
            self.assertTrue(cleanup[name], cleanup)
        self.assertFalse(cleanup["remaining_child_pids"])

    def test_metadata_logs_do_not_retain_protocol_or_stderr_payloads(self):
        script = 'import sys,json\nprint("private stderr",file=sys.stderr,flush=True)\nfor line in sys.stdin:\n r=json.loads(line); print(json.dumps({"id":r["id"],"result":{"text":"private result"}}),flush=True)\n'
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            client = self.client(root, script, record_payloads=False)
            try:
                self.assertEqual("private result", client.request("echo", {"private": "argument"})["text"])
            finally:
                cleanup = client.close()
            self.assert_closed(cleanup)
            for path in (root / "run").glob("*.log"):
                self.assertNotIn("private", path.read_text())
            for path in (root / "run").glob("*.ndjson"):
                values = [json.loads(line) for line in path.read_text().splitlines()]
                self.assertTrue(all(set(value) == {"bytes", "sha256"} for value in values))

    def test_blocked_stdin_is_bounded_and_all_owned_io_stops(self):
        with tempfile.TemporaryDirectory() as directory:
            client = self.client(Path(directory), "import time\ntime.sleep(60)\n", write_timeout=0.05)
            started = time.monotonic()
            try:
                with self.assertRaises((TimeoutError, transport.ProtocolError)):
                    client.send({"payload": "x" * 1_000_000})
            finally:
                cleanup = client.close()
            self.assertLess(time.monotonic() - started, 5)
            self.assertTrue(cleanup["forced"])
            self.assert_closed(cleanup)

    def test_bad_and_oversized_protocol_aborts_owned_process(self):
        for script in ('import sys,time\nprint("{broken",flush=True)\ntime.sleep(60)\n',
                       'import sys,time\nprint("x"*2200000,flush=True)\ntime.sleep(60)\n'):
            with self.subTest(script=script), tempfile.TemporaryDirectory() as directory:
                client = self.client(Path(directory), script)
                try:
                    with self.assertRaises(transport.ProtocolError):
                        client.receive(3)
                finally:
                    self.assert_closed(client.close())

    def test_real_descendant_cleanup_and_birth_mismatch_filter(self):
        script = 'import subprocess,sys,time,json\np=subprocess.Popen([sys.executable,"-c","import time;time.sleep(60)"])\nprint(json.dumps({"child":p.pid}),flush=True)\nfor line in sys.stdin: pass\n'
        with tempfile.TemporaryDirectory() as directory:
            client = self.client(Path(directory), script)
            try:
                child = client.receive(3)["child"]
                client._capture_descendants()
                self.assertIn(child, client.descendants)
                birth = client.descendants[child]
                client.descendants[child] = birth + 100
                try:
                    self.assertNotIn(child, [process.pid for process in client._owned_descendants()])
                finally:
                    client.descendants[child] = birth
            finally:
                self.assert_closed(client.close())
            self.assertEqual(client.closed_result, client.close())

    def test_cancel_check_interrupts_blocked_rpc_without_new_request(self):
        with tempfile.TemporaryDirectory() as directory:
            client = self.client(Path(directory), "import sys\nfor line in sys.stdin: pass\n")
            calls = 0

            def check():
                nonlocal calls
                calls += 1
                if calls > 1:
                    raise controller.ControllerFailure("CANCELLED")

            try:
                with self.assertRaises(controller.ControllerFailure):
                    client.request("hang", {}, timeout=10, check=check)
                self.assertEqual(1, client.sequence)
            finally:
                self.assert_closed(client.close())


if __name__ == "__main__":
    unittest.main(verbosity=2)

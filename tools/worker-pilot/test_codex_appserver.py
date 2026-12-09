import json
from collections import deque
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

import codex_appserver as module


FAKE_SERVER = '''import json,sys
for line in sys.stdin:
    request=json.loads(line)
    if "id" not in request:
        continue
    method=request["method"]
    if method=="hang":
        continue
    if method=="malformed":
        print("{broken",flush=True)
        break
    if method=="wrong-id":
        print(json.dumps({"id":request["id"]+1,"result":{}}),flush=True)
        continue
    if method=="error":
        print(json.dumps({"id":request["id"],"error":{"message":"private provider body"}}),flush=True)
        continue
    print(json.dumps({"method":"status","params":{}}),flush=True)
    print(json.dumps({"id":request["id"],"result":{"echo":request["params"]}}),flush=True)
'''


class CodexAppServerTest(unittest.TestCase):
    def test_dynamic_probe_refuses_inherited_servers_before_starting_a_turn(self):
        for status in [{"data": [{"name": "inherited", "tools": {}}]},
                       {"data": [], "nextCursor": "uninspected-page"}]:
            with self.subTest(status=status):
                class InheritedClient:
                    def request(self, method, params):
                        if method == "thread/start":
                            return {"thread": {"id": "owned-thread"}}
                        if method == "mcpServerStatus/list":
                            return status
                        raise AssertionError("Model inference began before MCP isolation")

                with self.assertRaises(module.ProtocolError):
                    module.dynamic_tool_probe(InheritedClient(), Path.cwd(), "chosen")

    def test_probe_refuses_enabled_or_missing_feature_controls_before_inference(self):
        features = ["shell_tool", "shell_snapshot",
                    "multi_agent", "view_image", "sleep_tool", "apps", "memories", "hooks", "request_permissions_tool"]
        for unsafe in ["multi_agent", "view_image", "disabled-host", "missing-hooks"]:
            with self.subTest(unsafe=unsafe), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                executable = root / "fixture.exe"
                executable.write_bytes(b"fixture")
                command_seen = []

                class UnsafeClient:
                    def __init__(self, command, cwd, output, environment):
                        output.mkdir()
                        command_seen.extend(command)
                        self.process = mock.Mock(pid=0)

                    def request(self, method, params):
                        return {"initialize": {}, "account/read": {"account": {"type": "chatgpt"}},
                                "model/list": {"data": [{"id": "chosen"}]},
                                "experimentalFeature/list": {"data": [
                                    {"name": name, "enabled": name == unsafe} for name in features
                                    if not (unsafe == "missing-hooks" and name == "hooks")] + [
                                    {"name": "code_mode_host", "enabled": unsafe != "disabled-host"}]}}[method]

                    def send(self, message):
                        pass

                    def close(self):
                        return {"exit_code": 0, "forced": False, "reader_stopped": True}

                with mock.patch.object(module, "CodexAppServer", UnsafeClient), \
                     mock.patch.object(module, "observe_connections", return_value=None), \
                     mock.patch.object(module, "dynamic_tool_probe", side_effect=AssertionError("model inference")):
                    result = module.preflight(executable, root, root / "run", "http://127.0.0.1:10809",
                                              "chosen", probe=True)
                self.assertEqual("failed", result["status"])
                self.assertEqual("ProtocolError", result["error_type"])
                self.assertEqual(0, result["model_requests"])
                for name in features:
                    self.assertIn("features." + name + "=false", command_seen)
                self.assertIn("features.code_mode_host=true", command_seen)

    def test_dynamic_tool_result_and_interrupted_turn_are_both_verified(self):
        class ScriptedClient:
            def __init__(self):
                self.turns = 0
                self.pending = deque()
                self.sent = []

            def request(self, method, params):
                if method == "thread/start":
                    return {"thread": {"id": "owned-thread"}}
                if method == "mcpServerStatus/list":
                    return {"data": [{"name": "disabled-server", "runtimeStatus": "disabled", "tools": {}}]}
                self.turns += 1
                identity = "turn-" + str(self.turns)
                self.pending.append({"method": "item/tool/call", "id": "tool-" + str(self.turns), "params": {
                    "tool": "probe_echo", "arguments": {"message": "owned-fixture"}}})
                if self.turns == 1:
                    self.pending.extend([
                        {"method": "item/completed", "params": {"item": {"type": "agentMessage", "text": "owned-fixture"}}},
                        {"method": "turn/completed", "params": {"turn": {"id": identity, "status": "completed"}}}])
                return {"turn": {"id": identity}}

            def next_event(self, timeout):
                return self.pending.popleft()

            def send(self, message):
                self.sent.append(message)
                if message.get("method") == "turn/interrupt":
                    self.pending.extend([{"id": "owned-interrupt", "result": {}},
                        {"method": "turn/completed", "params": {"turn": {"id": "turn-2", "status": "interrupted"}}}])

        client = ScriptedClient()
        result = module.dynamic_tool_probe(client, Path.cwd(), "chosen")
        self.assertEqual(["completed", "interrupted"], [phase["status"] for phase in result["phases"]])
        self.assertEqual(1, sum(message.get("method") == "turn/interrupt" for message in client.sent))
        self.assertEqual([True, False], [message["result"]["success"] for message in client.sent if "result" in message])

    def test_dynamic_probe_rejects_an_unexpected_builtin_operation(self):
        class UnexpectedClient:
            def request(self, method, params):
                if method == "mcpServerStatus/list":
                    return {"data": []}
                return {"thread": {"id": "owned-thread"}} if method == "thread/start" else {"turn": {"id": "turn"}}

            def next_event(self, timeout):
                return {"method": "item/started", "params": {"item": {"type": "commandExecution"}}}

        with self.assertRaises(module.ProtocolError):
            module.dynamic_tool_probe(UnexpectedClient(), Path.cwd(), "chosen")

    def client(self, root):
        script = root / "fake.py"
        script.write_text(FAKE_SERVER, encoding="utf-8")
        return module.CodexAppServer([sys.executable, str(script)], root, root / "run", os.environ.copy())

    def test_response_identity_notifications_primary_log_and_graceful_eof(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            client = self.client(root)
            try:
                self.assertEqual({"echo": {"value": 1}}, client.request("echo", {"value": 1}))
                self.assertEqual(1, client.notifications_seen)
            finally:
                cleanup = client.close()
            self.assertEqual(0, cleanup["exit_code"])
            self.assertFalse(cleanup["forced"])
            events = [json.loads(line) for line in (root / "run/server.ndjson").read_text().splitlines()]
            self.assertEqual("status", events[0]["method"])
            self.assertEqual({"echo": {"value": 1}}, events[1]["result"])

    def test_error_mismatched_identity_and_malformed_json_are_failures(self):
        for method in ["error", "wrong-id", "malformed"]:
            with self.subTest(method=method), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                client = self.client(root)
                try:
                    with self.assertRaises(module.ProtocolError) as caught:
                        client.request(method, {}, timeout=2)
                    self.assertNotIn("private provider body", str(caught.exception))
                finally:
                    self.assertTrue(client.close()["reader_stopped"])

    def test_timeout_leaves_the_same_owned_process_available_for_cleanup(self):
        with tempfile.TemporaryDirectory() as directory:
            client = self.client(Path(directory))
            try:
                with self.assertRaises(TimeoutError):
                    client.request("hang", {}, timeout=0.05)
                self.assertIsNone(client.process.poll())
            finally:
                self.assertFalse(client.close()["forced"])

    def test_preflight_requires_the_subscription_and_sanitizes_account_metadata(self):
        for account_type in ["chatgpt", "apiKey"]:
            with self.subTest(account_type=account_type), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                executable = root / "codex-fixture.exe"
                executable.write_bytes(b"synthetic executable")
                calls = []

                class FakeClient:
                    def __init__(self, command, cwd, output, environment):
                        output.mkdir()
                        self.environment = environment

                    def request(self, method, params):
                        calls.append(method)
                        return {"initialize": {}, "account/read": {"account": {
                            "type": account_type, "email": "private@example.invalid", "planType": "pro"}},
                            "model/list": {"data": [{"id": "chosen", "model": "chosen"}], "nextCursor": None},
                            "experimentalFeature/list": {"data": []}}[method]

                    def send(self, message):
                        pass

                    def close(self):
                        return {"exit_code": 0, "forced": False, "reader_stopped": True}

                with mock.patch.object(module, "CodexAppServer", FakeClient):
                    result = module.preflight(executable, root, root / "run", "http://127.0.0.1:10809", "chosen")
                self.assertNotIn("private@example.invalid", json.dumps(result))
                self.assertEqual("passed" if account_type == "chatgpt" else "failed", result["status"])
                if account_type == "apiKey":
                    self.assertNotIn("model/list", calls)
                self.assertEqual(0, result["model_requests"])


if __name__ == "__main__":
    unittest.main()

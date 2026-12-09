"""Recording proxy tests use injected transport fixtures and loopback HTTP only."""

from concurrent.futures import ThreadPoolExecutor
from copy import deepcopy
import http.client
import json
from pathlib import Path
import tempfile
import threading
import unittest
from unittest import mock

import recording_provider as proxy


KEY = "fixture-secret-api-key"


def response(finish="stop", content="done"):
    message = {"role": "assistant", "content": content}
    if finish == "tool_calls":
        message["content"] = None
        message["tool_calls"] = [{"id": "read-one", "type": "function", "function": {
            "name": "read_file", "arguments": '{"path":"WorkerPilot/src/Module.bsl"}'}}]
    return json.dumps({"id": "gen-fixture-1", "model": proxy.MODEL,
                       "choices": [{"message": message, "finish_reason": finish}],
                       "usage": {"prompt_tokens": 12, "completion_tokens": 8, "total_tokens": 20,
                                 "cost": 0.0001, "prompt_tokens_details": {"cached_tokens": 2}}}).encode("utf-8")


def request(**options):
    return {"model": proxy.MODEL, "messages": [{"role": "user", "content": "Fix the synthetic sum function"}],
            **options}


class FakeHelper:
    def __init__(self, responses=None):
        self.responses = list(responses or [])
        self.calls = []
        self.key_reads = []
        self.events = []
        self.budget = None

    def utc_now(self):
        return "2026-11-07T00:00:00+00:00"

    def read_api_key(self, name):
        self.key_reads.append(name)
        return KEY

    def atomic_write_bytes(self, path, value):
        path = Path(path)
        self.events.append(("bytes", path.name))
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(value)

    def atomic_write_json(self, path, value):
        path = Path(path)
        self.events.append(("json", path.name))
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(value, ensure_ascii=False), encoding="utf-8")

    def safe_response_headers(self, headers):
        allowed = {"content-type", "x-request-id", "cf-ray", "date"}
        return {key: value for key, value in headers.items() if key.casefold() in allowed}

    def request_bytes(self, url, method, headers, payload, timeout):
        state = json.loads(self.budget.read_text(encoding="utf-8"))
        if state["pending_request"] != state["reserved_requests"] or state["reserved_requests"] < 1:
            raise AssertionError("Reservation must be durable before transport")
        self.calls.append({"url": url, "method": method, "headers": headers,
                           "payload": json.loads(payload), "timeout": timeout})
        value = self.responses.pop(0)
        if isinstance(value, BaseException):
            raise value
        return value


class SimulatedCrash(BaseException):
    pass


class RecordingProviderTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.output = self.root / "audit"
        self.budget = self.root / "budget.json"
        self.providers = []

    def tearDown(self):
        for provider in reversed(self.providers):
            provider.close()

    def provider(self, replies=None, output=None, **options):
        helper = FakeHelper(replies)
        helper.budget = self.budget
        provider = proxy.RecordingProvider(helper, output or self.output, self.budget, **options)
        self.providers.append(provider)
        return provider, helper

    def test_requested_reasoning_effort_is_bound_to_both_budget_and_wire(self):
        provider, helper = self.provider([(200, {}, response())], reasoning_effort="xhigh",
                                         spend_limit_usd="0.10", input_price_per_million="0.50",
                                         output_price_per_million="2.00")
        status, _, _ = provider.complete(request())
        self.assertEqual(200, status)
        self.assertEqual({"effort": "xhigh"}, helper.calls[0]["payload"]["reasoning"])
        self.assertTrue(helper.calls[0]["payload"]["provider"]["require_parameters"])
        self.assertEqual({"effort": "xhigh"}, json.loads(self.budget.read_text(encoding="utf-8"))
                         ["configuration"]["reasoning"])

    def close_provider(self, provider):
        provider.close()
        self.providers.remove(provider)

    def receipt(self, number=1):
        return json.loads((self.output / f"request-{number:04d}/receipt.json").read_text(encoding="utf-8"))

    def test_tool_calls_and_final_content_are_recorded_and_tokens_capped(self):
        provider, helper = self.provider([(200, {"Content-Type": "application/json"}, response("tool_calls")),
                                          (200, {}, response())])
        incoming = request(max_tokens=99999)
        original = deepcopy(incoming)
        status, _headers, raw = provider.complete(incoming)
        self.assertEqual(200, status)
        self.assertEqual(response("tool_calls"), raw)
        self.assertEqual(original, incoming)
        provider.complete(request(max_tokens=20))
        self.assertEqual(["OPENROUTER_API_KEY"], helper.key_reads)
        self.assertEqual([2048, 20], [call["payload"]["max_tokens"] for call in helper.calls])
        self.assertTrue(all(call["url"] == proxy.UPSTREAM and call["method"] == "POST" for call in helper.calls))
        self.assertTrue(all(call["payload"]["model"] == proxy.MODEL for call in helper.calls))
        self.assertEqual("tool_calls", self.receipt()["finish_reason"])
        self.assertEqual("passed", self.receipt()["status"])
        self.assertEqual("reported_in_completion", self.receipt()["cost_status"])
        self.assertEqual(0.0001, self.receipt()["cost"])
        self.assertEqual("gen-fixture-1", self.receipt()["generation_id"])
        self.assertEqual(20, self.receipt()["usage"]["total_tokens"])
        timing = json.loads((self.output / "request-0001/timing.json").read_text(encoding="utf-8"))
        self.assertGreaterEqual(timing["upstream_wall_ms"], 0)
        self.assertGreaterEqual(timing["audit_write_wall_ms"], 0)
        self.assertGreaterEqual(timing["proxy_wall_ms"], timing["upstream_wall_ms"])
        self.assertEqual("deferred_until_after_worker_result", self.receipt()["generation_metadata_status"])

    def test_configurable_request_limit_preserves_default_and_restart_configuration(self):
        helper = FakeHelper([(200, {}, response())] * 8)
        helper.budget = self.budget
        provider = proxy.RecordingProvider(helper, self.output, self.budget, request_limit=8)
        self.providers.append(provider)
        for _ in range(7):
            provider.complete(request())
        self.assertEqual(7, provider.health()["reserved_requests"])
        self.assertEqual(8, provider.health()["request_limit"])
        self.assertFalse(provider.health()["halted"])
        self.close_provider(provider)
        with self.assertRaises(proxy.ProxyRejected) as changed:
            proxy.RecordingProvider(helper, self.output, self.budget, request_limit=6)
        self.assertEqual("budget_configuration_mismatch", changed.exception.code)
        restarted = proxy.RecordingProvider(helper, self.output, self.budget, request_limit=8)
        self.providers.append(restarted)
        restarted.complete(request())
        self.assertEqual(8, restarted.health()["reserved_requests"])
        self.assertTrue(restarted.health()["halted"])
        self.assertEqual(2048, restarted.health()["max_tokens"])
        with self.assertRaises(proxy.ProxyRejected):
            restarted.complete(request())
        self.assertEqual(8, len(helper.calls))

    def test_invalid_configurable_request_limit_is_refused_before_key_or_budget_access(self):
        for value in (0, -1, True, 6.0, "48", None):
            with self.subTest(value=value):
                helper = FakeHelper()
                with self.assertRaisesRegex(ValueError, "positive integer"):
                    proxy.RecordingProvider(helper, self.output, self.budget, request_limit=value)
                self.assertEqual([], helper.key_reads)
                self.assertFalse(self.budget.exists())

    def test_raw_is_saved_before_parse_and_validation_for_failure_variants(self):
        for status, raw, expected in [(200, b"invalid-json", "invalid_response"),
                                      (500, b'{"error":{"message":"upstream failure"}}', "http_error"),
                                      (200, response("length"), "length")]:
            with self.subTest(expected=expected), tempfile.TemporaryDirectory() as temporary:
                helper = FakeHelper([(status, {}, raw)])
                output = Path(temporary) / "audit"
                budget = Path(temporary) / "budget.json"
                helper.budget = budget
                provider = proxy.RecordingProvider(helper, output, budget)
                parsed = []
                real_parser = proxy.parse_response

                def inspect_saved(body):
                    self.assertEqual(raw, (output / "request-0001/raw-response.json").read_bytes())
                    self.assertIn(("bytes", "raw-response.json"), helper.events)
                    parsed.append(True)
                    return real_parser(body)

                try:
                    with mock.patch.object(proxy, "parse_response", side_effect=inspect_saved):
                        forwarded_status, _headers, forwarded = provider.complete(request())
                    self.assertEqual([True], parsed)
                    self.assertEqual(status, forwarded_status)
                    self.assertEqual(raw, forwarded)
                    receipt = json.loads((output / "request-0001/receipt.json").read_text(encoding="utf-8"))
                    self.assertTrue(receipt["raw_saved"])
                    self.assertEqual(expected, receipt["status"])
                    self.assertTrue(provider.health()["halted"])
                    with self.assertRaises(proxy.ProxyRejected):
                        provider.complete(request())
                    self.assertEqual(1, len(helper.calls))
                finally:
                    provider.close()

    def test_transport_error_halts_without_storing_key_or_exception_message(self):
        provider, helper = self.provider([TimeoutError("Authorization Bearer " + KEY)])
        with self.assertRaises(proxy.ProxyRejected) as failure:
            provider.complete(request())
        self.assertEqual("upstream_transport_error", failure.exception.code)
        receipt = self.receipt()
        self.assertFalse(receipt["raw_saved"])
        self.assertEqual("TimeoutError", receipt["transport_error_type"])
        self.assertNotIn(KEY, json.dumps(receipt))
        self.assertNotIn("Authorization", json.dumps(receipt))
        self.assertTrue(provider.health()["halted"])
        self.assertEqual(1, provider.health()["reserved_requests"])
        with self.assertRaises(proxy.ProxyRejected):
            provider.complete(request())
        self.assertEqual(1, len(helper.calls))

    def test_six_reservations_are_enforced_and_persist_across_restart(self):
        provider, helper = self.provider([(200, {}, response())] * 6)
        for _index in range(6):
            provider.complete(request())
        with self.assertRaises(proxy.ProxyRejected):
            provider.complete(request())
        self.assertEqual(6, len(helper.calls))
        self.close_provider(provider)
        restarted, new_helper = self.provider([(200, {}, response())])
        self.assertEqual(6, restarted.health()["reserved_requests"])
        self.assertTrue(restarted.health()["halted"])
        with self.assertRaises(proxy.ProxyRejected):
            restarted.complete(request())
        self.assertEqual([], new_helper.calls)

    def test_successful_restart_continues_the_same_counter(self):
        provider, _helper = self.provider([(200, {}, response())])
        provider.complete(request())
        self.close_provider(provider)
        restarted, new_helper = self.provider([(200, {}, response())])
        restarted.complete(request())
        self.assertEqual(2, restarted.health()["reserved_requests"])
        self.assertTrue((self.output / "request-0002/raw-response.json").is_file())
        self.assertEqual(1, len(new_helper.calls))

    def test_reserved_request_after_crash_is_consumed_and_halts_restart(self):
        provider, helper = self.provider([SimulatedCrash()])
        with self.assertRaises(SimulatedCrash):
            provider.complete(request())
        state = json.loads(self.budget.read_text(encoding="utf-8"))
        self.assertEqual(1, state["reserved_requests"])
        self.assertEqual(1, state["pending_request"])
        self.assertEqual(1, len(helper.calls))
        self.close_provider(provider)
        restarted, new_helper = self.provider([(200, {}, response())])
        self.assertEqual("interrupted_reserved_request", restarted.health()["halt_reason"])
        with self.assertRaises(proxy.ProxyRejected):
            restarted.complete(request())
        self.assertEqual([], new_helper.calls)
        self.assertTrue(json.loads(self.budget.read_text(encoding="utf-8"))["halted"])

    def test_rejects_changed_configuration_and_parallel_process_owner(self):
        provider, _helper = self.provider()
        with self.assertRaises(OSError):
            self.provider()
        self.close_provider(provider)
        with self.assertRaises(proxy.ProxyRejected) as failure:
            self.provider(output=self.root / "other-output")
        self.assertEqual("budget_configuration_mismatch", failure.exception.code)

    def test_concurrent_callers_share_one_six_request_budget(self):
        provider, helper = self.provider([(200, {}, response())] * 6)

        def invoke(_index):
            try:
                provider.complete(request())
                return True
            except proxy.ProxyRejected:
                return False

        with ThreadPoolExecutor(max_workers=12) as pool:
            outcomes = list(pool.map(invoke, range(12)))
        self.assertEqual(6, sum(outcomes))
        self.assertEqual(6, len(helper.calls))
        self.assertEqual(6, provider.health()["reserved_requests"])

    def test_invalid_client_options_do_not_reserve_or_call_upstream(self):
        provider, helper = self.provider()
        invalid = [request(model="other-model"), request(stream=True), request(max_tokens=True),
                   request(max_tokens=0), request(n=2), request(n=True), request(max_completion_tokens=99999),
                   request(messages=[{"role": "user", "content": [{"type": "image_url"}]}])]
        for payload in invalid:
            with self.subTest(payload=payload), self.assertRaises(proxy.ProxyRejected):
                provider.complete(payload)
        self.assertEqual(0, provider.health()["reserved_requests"])
        self.assertEqual([], helper.calls)

    def test_reservation_write_failure_halts_before_any_upstream_request(self):
        provider, helper = self.provider([(200, {}, response())])
        original = helper.atomic_write_json
        failed = []

        def fail_once(path, value):
            if Path(path) == self.budget and value["reserved_requests"] == 1 and not failed:
                failed.append(True)
                raise OSError("fixture storage unavailable")
            original(path, value)

        with mock.patch.object(helper, "atomic_write_json", side_effect=fail_once):
            with self.assertRaises(proxy.ProxyRejected) as failure:
                provider.complete(request())
        self.assertEqual("recording_failure", failure.exception.code)
        self.assertEqual([], helper.calls)
        self.assertTrue(provider.health()["halted"])
        self.assertTrue(json.loads(self.budget.read_text(encoding="utf-8"))["halted"])

    def test_raw_write_failure_consumes_the_request_and_forbids_retry(self):
        provider, helper = self.provider([(200, {}, response())])
        original = helper.atomic_write_bytes

        def fail_raw(path, value):
            if Path(path).name == "raw-response.json":
                raise OSError("fixture raw storage unavailable")
            original(path, value)

        with mock.patch.object(helper, "atomic_write_bytes", side_effect=fail_raw):
            with self.assertRaises(proxy.ProxyRejected):
                provider.complete(request())
        self.assertEqual(1, len(helper.calls))
        self.assertEqual(1, provider.health()["reserved_requests"])
        self.assertTrue(provider.health()["halted"])
        with self.assertRaises(proxy.ProxyRejected):
            provider.complete(request())
        self.assertEqual(1, len(helper.calls))

    def test_receipt_projects_safe_metadata_without_response_text_or_authorization(self):
        data = json.loads(response())
        data["id"] = "gen-" + KEY
        data["usage"]["secret"] = KEY
        data["choices"][0]["message"]["content"] = "PRIVATE_RESPONSE_CONTENT"
        headers = {"Content-Type": "application/json", "Authorization": "Bearer " + KEY,
                   "Set-Cookie": "private", "X-Request-Id": KEY}
        provider, _helper = self.provider([(200, headers, json.dumps(data).encode("utf-8"))])
        provider.complete(request())
        receipt = self.receipt()
        rendered = json.dumps(receipt)
        self.assertNotIn(KEY, rendered)
        self.assertNotIn("Authorization", rendered)
        self.assertNotIn("PRIVATE_RESPONSE_CONTENT", rendered)
        self.assertNotIn("Set-Cookie", rendered)
        self.assertIsNone(receipt["generation_id"])
        self.assertEqual({"Content-Type": "application/json"}, receipt["response_headers"])

    def test_loopback_handler_forwards_exact_upstream_body_and_status(self):
        raw = b'{"error":{"message":"fixture-http-error"}}'
        provider, helper = self.provider([(500, {"Content-Type": "application/json"}, raw)])
        server = proxy.make_server(provider, 0)
        thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True)
        thread.start()
        connection = http.client.HTTPConnection("127.0.0.1", server.server_address[1], timeout=2)
        try:
            connection.request("POST", "/v1/chat/completions", json.dumps(request()),
                               {"Content-Type": "application/json"})
            reply = connection.getresponse()
            self.assertEqual(500, reply.status)
            self.assertEqual(raw, reply.read())
            self.assertEqual(1, len(helper.calls))
        finally:
            connection.close()
            server.shutdown()
            server.server_close()
            thread.join(2)


if __name__ == "__main__":
    unittest.main()

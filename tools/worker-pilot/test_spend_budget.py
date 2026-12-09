"""Spend admission must reject requests before the paid transport is entered."""

from decimal import Decimal
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock

import recording_provider as proxy
from test_recording_provider import FakeHelper, request, response


class SpendBudgetTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.output = self.root / "audit"
        self.budget = self.root / "budget.json"
        self.providers = []
        self.addCleanup(self.close_providers)

    def close_providers(self):
        for provider in self.providers:
            provider.close()

    def close_provider(self, provider):
        provider.close()
        self.providers.remove(provider)

    def bounded_provider(self, replies=None, limit="0.001"):
        helper = FakeHelper(replies)
        helper.budget = self.budget
        provider = proxy.RecordingProvider(
            helper, self.output, self.budget,
            spend_limit_usd=limit,
            input_price_per_million="0.50",
            output_price_per_million="2.00")
        self.providers.append(provider)
        return provider, helper

    def test_request_above_available_budget_never_reaches_transport(self):
        provider, helper = self.bounded_provider([(200, {}, response())])
        with self.assertRaises(proxy.ProxyRejected) as failure:
            provider.complete(request())
        self.assertEqual("spend_limit_reached", failure.exception.code)
        self.assertEqual([], helper.calls)
        self.assertEqual(0, provider.health()["reserved_requests"])

    def test_reservation_is_durable_before_transport_and_settles_reported_cost(self):
        provider, helper = self.bounded_provider([(200, {}, response())], limit="0.05")
        transport = helper.request_bytes

        def inspect_reservation(*arguments):
            state = json.loads(self.budget.read_text(encoding="utf-8"))
            self.assertGreater(Decimal(state["pending_max_cost_usd"]), 0)
            self.assertLessEqual(Decimal(state["pending_max_cost_usd"]), Decimal("0.05"))
            return transport(*arguments)

        helper.request_bytes = inspect_reservation
        provider.complete(request())
        state = json.loads(self.budget.read_text(encoding="utf-8"))
        self.assertEqual(Decimal("0.0001"), Decimal(state["accounted_cost_usd"]))
        self.assertEqual(Decimal(0), Decimal(state["pending_max_cost_usd"]))
        self.assertEqual({"prompt": 0.5, "completion": 2.0, "request": 0},
                         helper.calls[0]["payload"]["provider"]["max_price"])

    def test_unknown_cost_consumes_reservation_and_halts_after_saving_raw(self):
        data = json.loads(response())
        del data["usage"]["cost"]
        raw = json.dumps(data).encode("utf-8")
        provider, helper = self.bounded_provider([(200, {}, raw)], limit="0.05")
        provider.complete(request())
        state = json.loads(self.budget.read_text(encoding="utf-8"))
        self.assertGreater(Decimal(state["accounted_cost_usd"]), 0)
        self.assertEqual("cost_unavailable", provider.health()["halt_reason"])
        self.assertEqual(raw, (self.output / "request-0001/raw-response.json").read_bytes())
        with self.assertRaises(proxy.ProxyRejected):
            provider.complete(request())
        self.assertEqual(1, len(helper.calls))

    def test_spend_is_retained_after_restart_and_cannot_be_reset_in_place(self):
        provider, _helper = self.bounded_provider([(200, {}, response())], limit="0.05")
        provider.complete(request())
        self.close_provider(provider)
        restarted, helper = self.bounded_provider([(200, {}, response())], limit="0.05")
        self.assertEqual(Decimal("0.0001"), Decimal(restarted.health()["accounted_cost_usd"]))
        state = json.loads(self.budget.read_text(encoding="utf-8"))
        state["accounted_cost_usd"] = "0"
        self.budget.write_text(json.dumps(state), encoding="utf-8")
        with self.assertRaises(proxy.ProxyRejected) as failure:
            restarted.complete(request())
        self.assertEqual("budget_state_changed", failure.exception.code)
        self.assertEqual([], helper.calls)

    def test_invalid_spend_limits_and_prices_are_rejected_without_transport(self):
        for field in ["spend_limit_usd", "input_price_per_million", "output_price_per_million"]:
            for value in ["0", "-1", "NaN", "Infinity", "invalid", None]:
                options = {"spend_limit_usd": "0.50", "input_price_per_million": "0.50",
                           "output_price_per_million": "2.00", field: value}
                with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                    proxy.RecordingProvider(FakeHelper(), self.output, self.budget, **options)

    def test_reported_cost_above_reservation_is_saved_and_halts(self):
        data = json.loads(response())
        data["usage"]["cost"] = 0.02
        provider, helper = self.bounded_provider([(200, {}, json.dumps(data).encode())], limit="0.05")
        provider.complete(request())
        self.assertEqual("reported_cost_exceeds_reservation", provider.health()["halt_reason"])
        self.assertEqual(Decimal("0.02"), Decimal(provider.health()["accounted_cost_usd"]))
        with self.assertRaises(proxy.ProxyRejected):
            provider.complete(request())
        self.assertEqual(1, len(helper.calls))

    def test_interrupted_reservation_is_retained_across_restart(self):
        class SimulatedCrash(BaseException):
            pass

        provider, _helper = self.bounded_provider([SimulatedCrash()], limit="0.05")
        with self.assertRaises(SimulatedCrash):
            provider.complete(request())
        reserved = provider.health()["pending_max_cost_usd"]
        self.close_provider(provider)
        restarted, helper = self.bounded_provider(limit="0.05")
        self.assertEqual(reserved, restarted.health()["pending_max_cost_usd"])
        self.assertEqual("interrupted_reserved_request", restarted.health()["halt_reason"])
        with self.assertRaises(proxy.ProxyRejected):
            restarted.complete(request())
        self.assertEqual([], helper.calls)


class RoutedAuditHelperTest(unittest.TestCase):
    def test_https_request_uses_exact_proxy_tunnel_and_preserves_raw_response(self):
        routed = proxy.RoutedAuditHelper(FakeHelper(), "http://127.0.0.1:10809")
        with mock.patch.object(proxy.http.client, "HTTPSConnection") as factory:
            connection = factory.return_value
            connection.getresponse.return_value.status = 500
            connection.getresponse.return_value.getheaders.return_value = [("Content-Type", "application/json")]
            connection.getresponse.return_value.read.return_value = b"exact raw fixture"
            result = routed.request_bytes(proxy.UPSTREAM, "POST", {"X-Fixture": "one"}, b"request", 3)
        factory.assert_called_once_with("127.0.0.1", 10809, timeout=3)
        connection.set_tunnel.assert_called_once_with("openrouter.ai", 443)
        connection.request.assert_called_once_with("POST", "/api/v1/chat/completions", body=b"request",
                                                   headers={"X-Fixture": "one"})
        connection.close.assert_called_once_with()
        self.assertEqual((500, {"Content-Type": "application/json"}, b"exact raw fixture"), result)

    def test_proxy_failure_closes_the_only_connection_and_propagates(self):
        routed = proxy.RoutedAuditHelper(FakeHelper(), "http://127.0.0.1:10809")
        with mock.patch.object(proxy.http.client, "HTTPSConnection") as factory:
            factory.return_value.request.side_effect = OSError("proxy unavailable")
            with self.assertRaises(OSError):
                routed.request_bytes(proxy.UPSTREAM, "POST", {}, b"request", 3)
            factory.assert_called_once()
            factory.return_value.close.assert_called_once_with()

    def test_invalid_proxy_or_destination_is_rejected(self):
        for uri in ["", "https://127.0.0.1:10809", "http://user:secret@127.0.0.1:10809",
                    "http://127.0.0.1", "http://127.0.0.1:10809/path"]:
            with self.subTest(uri=uri), self.assertRaises(ValueError):
                proxy.RoutedAuditHelper(FakeHelper(), uri)
        routed = proxy.RoutedAuditHelper(FakeHelper(), "http://127.0.0.1:10809")
        with self.assertRaises(ValueError):
            routed.request_bytes("https://other.invalid/path", "POST", {}, b"request", 3)


if __name__ == "__main__":
    unittest.main()

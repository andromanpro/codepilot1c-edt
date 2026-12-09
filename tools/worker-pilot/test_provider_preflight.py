import argparse
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest import mock

import provider_preflight as preflight
from test_recording_provider import FakeHelper


class ProviderPreflightTest(unittest.TestCase):
    def test_catalog_raw_is_saved_before_invalid_json_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            helper = FakeHelper()
            helper.route_info = {"network_route": "system-proxy"}
            helper.request_bytes = mock.Mock(return_value=(200, {}, b"invalid JSON"))
            with self.assertRaises(ValueError):
                preflight.catalog_model(helper, output)
            self.assertEqual(b"invalid JSON", (output / "models-raw.json").read_bytes())
            self.assertEqual(200, json.loads((output / "models-receipt.json").read_text())["http_status"])

    def test_catalog_requires_the_exact_model_and_keeps_its_receipt(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            helper = FakeHelper()
            helper.route_info = {}
            helper.request_bytes = mock.Mock(return_value=(200, {}, b'{"data":[{"id":"other"}]}'))
            with self.assertRaisesRegex(ValueError, "exact requested model"):
                preflight.catalog_model(helper, output)
            self.assertTrue((output / "models-receipt.json").is_file())

    def test_cli_uses_local_token_and_the_existing_audit_tool(self):
        command = preflight.audit_command(Path("audit.py"), Path("prompt.md"), Path("out"),
                                          "http://127.0.0.1:1234/v1/chat/completions", 1)
        self.assertEqual("audit.py", command[1])
        self.assertIn("CODEPILOT_PREFLIGHT_LOCAL_TOKEN", command)
        self.assertEqual("2048", command[command.index("--max-tokens") + 1])

    def test_unsuccessful_cli_stops_the_series_and_seals_admission(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            helper_file = root / "audit.py"
            helper_file.write_text("fixture")
            prompt = root / "prompt.md"
            prompt.write_text("synthetic")
            helper = FakeHelper()
            helper.route_info = {}
            args = argparse.Namespace(audit_helper=helper_file, prompt_file=[prompt, prompt],
                                      output=root / "out", proxy_uri="http://127.0.0.1:10809",
                                      catalog_only=False, spend_limit_usd="0.5",
                                      input_price_per_million="0.5", output_price_per_million="2")
            card = {"pricing": {"prompt": "0.0000001", "completion": "0.000001"}}
            failed = subprocess.CompletedProcess([], 2, b'{"status":"length"}', b"")
            with mock.patch.object(preflight, "load_helper", return_value=helper), \
                    mock.patch.object(preflight, "RoutedAuditHelper", return_value=helper), \
                    mock.patch.object(preflight, "catalog_model", return_value=card), \
                    mock.patch.object(preflight.subprocess, "run", return_value=failed) as run:
                result = preflight.run(args)
            self.assertEqual("failed", result["status"])
            self.assertEqual(1, run.call_count)
            self.assertTrue(result["grant_seal"]["sealed"])
            self.assertTrue(result["provider_final"]["grant_sealed"])


if __name__ == "__main__":
    unittest.main()

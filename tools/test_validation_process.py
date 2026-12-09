"""Small child-process controls for workstation resource receipts and serialization."""

import json
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

import validation_process


class ValidationProcessTest(unittest.TestCase):
    def test_memory_admission_waits_and_refuses_without_reserve(self):
        with patch.object(validation_process, "available_physical_bytes", side_effect=[100, 300]), \
                patch.object(validation_process.time, "sleep") as sleep:
            receipt = validation_process.wait_for_memory(200)
            self.assertEqual(300, receipt["available_bytes"])
            sleep.assert_called_once_with(1)
        with patch.object(validation_process, "available_physical_bytes", return_value=100):
            with self.assertRaisesRegex(RuntimeError, "reserve unavailable"):
                validation_process.wait_for_memory(200, timeout=0)

    def test_timeout_terminates_owned_child_and_saves_receipt(self):
        with tempfile.TemporaryDirectory() as directory:
            receipt = Path(directory) / "timeout.json"
            with self.assertRaises(subprocess.TimeoutExpired):
                validation_process.run([sys.executable, "-c", "import time; time.sleep(30)"],
                                       receipt, timeout=0.3)
            report = json.loads(receipt.read_text(encoding="utf-8"))
            self.assertEqual("failed", report["status"])
            self.assertEqual("TimeoutExpired", report["error_type"])
            self.assertIsNotNone(report["exit_code"])

    def test_records_owned_child_memory_and_failure_before_raising(self):
        with tempfile.TemporaryDirectory() as directory:
            receipt = Path(directory) / "resources.json"
            with self.assertRaises(subprocess.CalledProcessError):
                validation_process.run([sys.executable, "-c", "import time; time.sleep(0.7); raise SystemExit(7)"],
                                       receipt, check=True)
            report = json.loads(receipt.read_text(encoding="utf-8"))
            self.assertEqual(7, report["exit_code"])
            self.assertGreater(report["samples"], 0)
            self.assertGreater(report["peak_working_set_bytes"], 0)
            self.assertGreater(report["peak_commit_bytes"], 0)
            self.assertEqual("below_normal", report["priority"])

    def test_slot_serializes_independent_processes(self):
        with tempfile.TemporaryDirectory() as directory:
            marker = Path(directory) / "entered"
            script = ("import sys; from pathlib import Path; import validation_process; "
                      "slot=validation_process.validation_slot(); slot.__enter__(); "
                      "Path(sys.argv[1]).write_text('entered'); slot.__exit__(None,None,None)")
            with validation_process.validation_slot():
                child = subprocess.Popen([sys.executable, "-c", script, str(marker)],
                                         cwd=Path(__file__).parent, creationflags=subprocess.CREATE_NO_WINDOW)
                try:
                    time.sleep(0.8)
                    self.assertIsNone(child.poll())
                    self.assertFalse(marker.exists())
                except BaseException:
                    child.kill()
                    child.wait()
                    raise
            self.assertEqual(0, child.wait(timeout=5))
            self.assertTrue(marker.exists())


if __name__ == "__main__":
    unittest.main()

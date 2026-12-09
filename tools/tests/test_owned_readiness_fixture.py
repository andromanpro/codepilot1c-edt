"""Failure preservation in the private native source-checkpoint fixture."""
import hashlib
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest import mock
from contextlib import nullcontext

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))
importlib.import_module("source_identity")

spec = importlib.util.spec_from_file_location("owned_checkpoint_fixture", TOOLS / "inspect-owned-edt-readiness.py")
driver = importlib.util.module_from_spec(spec)
spec.loader.exec_module(driver)


class OwnedFixtureTests(unittest.TestCase):
    def setUp(self):
        private = driver.owned_stand_root()
        self.temporary = tempfile.TemporaryDirectory(prefix="source-checkpoint-offline-", dir=private)
        self.stand = Path(self.temporary.name).resolve(strict=True)
        self.assertEqual(private, self.stand.parent)
        self.addCleanup(self.temporary.cleanup)
        self.root = self.stand / "projects/Fixture"
        self.target = self.root / "src/Probe.bsl"
        self.target.parent.mkdir(parents=True)
        self.target.write_bytes(b"A A\n")
        self.session = self.stand / "result.json"
        self.session.write_text(json.dumps({"output": str(self.stand), "mcp_endpoint": "http://127.0.0.1:1/mcp"}))
        self.output = self.stand / "diagnostics/fixture"

    def run_fixture(self, call, *, cleanup=None, clock=None):
        client = SimpleNamespace(call=call, request=mock.Mock(), helper=SimpleNamespace(_post=mock.Mock()),
                                 authorization="synthetic", mcp_session="synthetic-session")
        client.native_readiness = lambda project: call("edt_infobase_state", {"project": project,
            "delivery_identity": True, "source_receipt": False})
        native = SimpleNamespace(Client=lambda *_args: client)
        module = SimpleNamespace(loader=SimpleNamespace(exec_module=lambda *_args: None))
        clock_patch = mock.patch.object(driver.time, "monotonic", side_effect=clock) if clock is not None else nullcontext()
        with mock.patch.object(driver.importlib.util, "spec_from_file_location", return_value=module), \
                mock.patch.object(driver.importlib.util, "module_from_spec", return_value=native), \
                mock.patch.object(driver, "inspect", side_effect=cleanup) as inspect, \
                clock_patch, mock.patch.object(driver.time, "sleep"):
            result = driver.verify_checkpoint_fixture(self.session, "Fixture", Path("unused"), "src/Probe.bsl",
                                                      self.output, ready_timeout_s=1)
        return result, inspect

    def test_preparation_timeout_preserves_error_and_does_not_refresh_or_rewrite_unchanged_source(self):
        before = self.target.stat().st_mtime_ns
        result, inspect = self.run_fixture(mock.Mock(return_value={"snapshot_stable": False}), clock=[0, 2, 3])
        self.assertEqual("failed", result["status"])
        self.assertEqual("TimeoutError", result["error_type"])
        self.assertTrue(result["restored_exact_bytes"])
        self.assertEqual(before, self.target.stat().st_mtime_ns)
        inspect.assert_not_called()
        self.assertEqual(result, json.loads((self.output / "result.json").read_text(encoding="utf-8")))

    def test_cleanup_failure_keeps_the_primary_failure_and_restores_original_bytes(self):
        source_calls = 0

        def call(_tool, arguments):
            nonlocal source_calls
            if not arguments["source_receipt"]:
                return {"snapshot_stable": True, "generation_available": True}
            source_calls += 1
            if source_calls == 3:
                raise ValueError("primary-fixture-error")
            digest = hashlib.sha256(b"src/Probe.bsl\0" + self.target.read_bytes() + b"\0").hexdigest()
            return {"source_snapshot_stable": True, "source_receipt": {"complete": True, "sha256": digest},
                    "source_capture_metrics": [{"strategy": "verified_v1_reuse", "read_bytes": 0}]}

        result, inspect = self.run_fixture(call, cleanup=TimeoutError("cleanup-state-unavailable"))
        self.assertEqual("failed", result["status"])
        self.assertEqual("primary-fixture-error", result["error"])
        self.assertEqual("cleanup-state-unavailable", result["cleanup_error"]["message"])
        self.assertTrue(result["restored_exact_bytes"])
        self.assertEqual(b"A A\n", self.target.read_bytes())
        self.assertEqual(1, inspect.call_count)
        self.assertEqual(result, json.loads((self.output / "result.json").read_text(encoding="utf-8")))

    def test_membership_phase_retains_the_first_unstable_attempt_and_its_reads(self):
        extra_observations = 0
        source_calls = 0

        def call(_tool, arguments):
            nonlocal extra_observations, source_calls
            if not arguments["source_receipt"]:
                return {"snapshot_stable": True, "generation_available": True}
            source_calls += 1
            paths = sorted((self.root / "src").glob("*"))
            digest = hashlib.sha256()
            for path in paths:
                digest.update(path.relative_to(self.root).as_posix().encode("utf-8") + b"\0")
                digest.update(path.read_bytes() + b"\0")
            stable = True
            read_bytes = sum(path.stat().st_size for path in paths)
            if (self.root / "src/NativeCheckpointProbe.txt").exists():
                extra_observations += 1
                stable = extra_observations > 1
                read_bytes = 23 if extra_observations == 1 else 0
            return {"source_snapshot_stable": stable,
                    "source_receipt": {"complete": True, "sha256": digest.hexdigest()},
                    "source_capture_metrics": [{"strategy": "full_fallback" if source_calls == 10 else "verified_v1_reuse",
                                                "read_bytes": read_bytes}]}

        result, _ = self.run_fixture(call)
        self.assertEqual("passed", result["status"], result.get("error"))
        added = next(phase for phase in result["phases"] if phase["name"] == "unregistered_source_added")
        self.assertEqual(2, len(added["attempts"]))
        self.assertEqual(23, added["total_read_bytes"])
        self.assertEqual(0, added["metrics"]["read_bytes"])
        self.assertFalse(added["attempts"][0]["source_snapshot_stable"])


if __name__ == "__main__":
    unittest.main()

import hashlib
import importlib.util
import json
from pathlib import Path
import sys
import tempfile
import types
import unittest
from unittest import mock


sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
specification = importlib.util.spec_from_file_location("prepare_worker_large_source",
    Path(__file__).resolve().parents[1] / "prepare-worker-large-source.py")
module = importlib.util.module_from_spec(specification)
specification.loader.exec_module(module)


class PrepareWorkerLargeSourceTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.source = self.root / "vendor.cf"
        self.source.write_bytes(b"vendor-source")
        self.executable = self.root / "ibcmd.exe"
        self.executable.write_bytes(b"owned-binary")
        self.evidence = self.root / "evidence.json"
        self.evidence.write_text(json.dumps({"status": "distribution_identity_verified", "version": "2.5.fixture",
            "files": {"1cv8.cf": {"path": str(self.source), "size_bytes": self.source.stat().st_size,
                "sha256": hashlib.sha256(self.source.read_bytes()).hexdigest()}}}), encoding="utf-8")
        self.output = self.root / "private-output"

    def export(self, command, receipt, **options):
        if command[1:3] == ["config", "export"]:
            self.assertTrue((self.output / "base-created").is_file())
            self.assertIn("--threads=1", command)
            directory = self.output / "xml"
            directory.mkdir()
            (directory / "Configuration.xml").write_text(
                '<MetaDataObject xmlns="fixture"><Configuration><Properties><Name>FixtureERP</Name>'
                '<Version>2.5.fixture</Version></Properties></Configuration></MetaDataObject>', encoding="utf-8")
        else:
            self.assertEqual(["infobase", "create"], command[1:3])
            (self.output / "base-created").touch()
        return types.SimpleNamespace(returncode=0)

    def test_creates_private_base_before_direct_cf_export_and_checks_version_and_hash(self):
        with mock.patch.object(module, "wait_for_memory", return_value={}), \
                mock.patch.object(module, "run_process", side_effect=self.export) as process:
            result = module.prepare(self.evidence, self.executable, self.output)
        self.assertEqual("passed", result["status"])
        self.assertEqual(2, process.call_count)
        self.assertEqual("FixtureERP", result["configuration"]["name"])
        self.assertEqual(result["source_cf_sha256"], result["source_cf_sha256_after"])
        self.assertFalse(result["edt_import_completed"])

    def test_failed_base_creation_prevents_export_and_preserves_failure_receipt(self):
        with mock.patch.object(module, "wait_for_memory", return_value={}), \
                mock.patch.object(module, "run_process", return_value=types.SimpleNamespace(returncode=2)) as process:
            with self.assertRaises(RuntimeError):
                module.prepare(self.evidence, self.executable, self.output)
        self.assertEqual(1, process.call_count)
        result = json.loads((self.output / "result.json").read_text(encoding="utf-8"))
        self.assertEqual("failed", result["status"])
        self.assertEqual(2, result["steps"][0]["exit_code"])

    def test_changed_cf_and_existing_output_are_rejected_before_starting_ibcmd(self):
        with mock.patch.object(module, "run_process") as process:
            self.source.write_bytes(b"changed-input")
            with self.assertRaises(ValueError):
                module.prepare(self.evidence, self.executable, self.output)
            with self.assertRaises(ValueError):
                module.prepare(self.evidence, self.executable, self.output)
        process.assert_not_called()


if __name__ == "__main__":
    unittest.main()

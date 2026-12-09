"""Negative controls for frozen resource-benchmark evidence."""

import hashlib
import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("benchmark_verifier", Path(__file__).with_name("verify-worker-resource-benchmark.py"))
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)


class BenchmarkVerifierTest(unittest.TestCase):
    def test_changed_or_escaped_frozen_input_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            (root / "inputs").mkdir()
            snapshot = root / "inputs/source.py"
            snapshot.write_bytes(b"original")
            digest = hashlib.sha256(snapshot.read_bytes()).hexdigest()
            manifest = {"input_hashes": {"source.py": digest},
                        "frozen_inputs": [{"source": "source.py", "snapshot": str(snapshot), "sha256": digest}]}
            self.assertEqual(1, verifier.verify_frozen_inputs(root, manifest))
            snapshot.write_bytes(b"changed")
            with self.assertRaisesRegex(ValueError, "content changed"):
                verifier.verify_frozen_inputs(root, manifest)
            outside = root / "outside.py"
            outside.write_bytes(b"original")
            manifest["frozen_inputs"][0]["snapshot"] = str(outside)
            with self.assertRaisesRegex(ValueError, "escaped"):
                verifier.verify_frozen_inputs(root, manifest)

    def test_missing_snapshot_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(ValueError, "incomplete"):
                verifier.verify_frozen_inputs(Path(directory).resolve(), {"input_hashes": {"source.py": "x"}})


if __name__ == "__main__":
    unittest.main()

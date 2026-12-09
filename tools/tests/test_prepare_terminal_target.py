import hashlib
import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest import mock

spec = importlib.util.spec_from_file_location("terminal_target", Path(__file__).parents[1] / "prepare-terminal-target.py")
target = importlib.util.module_from_spec(spec)
spec.loader.exec_module(target)


def manifest():
    return {"schema_version": 1, "artifacts": [{"id": "org.fixture", "version": "1.0",
             "sha256": hashlib.sha256(b"verified fixture").hexdigest(),
             "url": "https://download.eclipse.org/tools/fixture/plugins/org.fixture_1.0.jar"}]}


class PrepareTerminalTargetTest(unittest.TestCase):
    def test_duplicate_paths_and_nonofficial_urls_are_rejected(self):
        duplicated = manifest()
        duplicated["artifacts"] *= 2
        with self.assertRaises(ValueError):
            target.artifacts(duplicated)
        for field, value in [("id", "../escape"), ("url", "https://other.invalid/plugins/org.fixture_1.0.jar"),
                             ("sha256", "wrong")]:
            corrupted = manifest()
            corrupted["artifacts"][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                target.artifacts(corrupted)

    def run_fixture(self, content):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        specification = root / "target.json"
        specification.write_text(json.dumps(manifest()))
        downloader = root / "downloader.py"
        downloader.write_text("fixture")

        def download(command, **options):
            Path(command[command.index("--output") + 1]).write_bytes(content)
            return subprocess.CompletedProcess(command, 0, b"downloaded", b"")

        return root, specification, downloader, download

    def test_prepared_artifact_is_independently_rehashed(self):
        root, specification, downloader, download = self.run_fixture(b"verified fixture")
        with mock.patch.object(target.subprocess, "run", side_effect=download):
            result = target.prepare(specification, root / "out", downloader)
        self.assertEqual("passed", result["status"])
        self.assertEqual(1, len(result["artifacts"]))

    def test_successful_downloader_cannot_hide_corrupted_bytes(self):
        root, specification, downloader, download = self.run_fixture(b"corrupted fixture")
        with mock.patch.object(target.subprocess, "run", side_effect=download):
            with self.assertRaisesRegex(RuntimeError, "hash mismatch"):
                target.prepare(specification, root / "out", downloader)
        self.assertEqual("failed", json.loads((root / "out/result.json").read_text())["status"])


if __name__ == "__main__":
    unittest.main()

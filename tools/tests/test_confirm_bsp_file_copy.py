import os
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import Mock, patch


TOOL = Path(__file__).resolve().parents[1] / "confirm-bsp-file-copy.py"


class ConfirmBspFileCopyTest(unittest.TestCase):
    def setUp(self):
        self.tool = runpy.run_path(str(TOOL))

    def test_verification_requires_a_distinct_copy_and_rejects_replacement(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "source/1Cv8.1CD"
            target = root / "target/1Cv8.1CD"
            source.parent.mkdir()
            target.parent.mkdir()
            source.write_bytes(b"pristine source")
            receipt = {"source": str(source), "target": str(target), "sha256": self.tool["sha256"](source)}
            verify = self.tool["verify_copy"]
            os.link(source, target)
            with self.assertRaisesRegex(ValueError, "distinct"):
                verify(receipt, None)
            target.unlink()
            target.write_bytes(b"different base")
            with self.assertRaisesRegex(ValueError, "differs"):
                verify(receipt, None)

            target.write_bytes(source.read_bytes())
            _, proof = verify(receipt, None)
            confirmation = {"status": "confirmed", "copy": proof}
            target.write_bytes(b"1C changed the same owned file")
            self.assertEqual(verify(receipt, confirmation)[1], proof)
            target.rename(target.with_suffix(".old"))
            target.write_bytes(b"the file at the same path was replaced")
            with self.assertRaisesRegex(ValueError, "different file copy"):
                verify(receipt, confirmation)

    def test_inherited_blocking_marker_requires_new_id_then_replay_checks_current_id(self):
        settle = self.tool["settle_copy"]
        marker = Path("DoNotCopy.txt")
        db = Mock()
        db.ОбщегоНазначения.ИнформационнаяБазаФайловая.return_value = True
        original = {"blocked": True, "marker_matches": True, "identity": "source"}
        assigned = {"blocked": True, "marker_matches": True, "identity": "target"}
        confirm = db.БлокировкаРаботыСВнешнимиРесурсами.ЗапретитьРаботуСВнешнимиРесурсами

        first = {}
        with patch.dict(settle.__globals__, {"snapshot": Mock(side_effect=[original, assigned])}):
            settle(db, marker, first, True, None)
        confirm.assert_called_once()
        self.assertEqual(first["status"], "confirmed")
        self.assertEqual(first["source_bsp_identity"], "source")

        repeat = {}
        with patch.dict(settle.__globals__, {"snapshot": Mock(return_value=assigned)}):
            settle(db, marker, repeat, True, first)
        confirm.assert_called_once()
        self.assertEqual(repeat["status"], "already_confirmed")

        with patch.dict(settle.__globals__, {"snapshot": Mock(return_value=original)}):
            with self.assertRaisesRegex(RuntimeError, "differs from the previous confirmation"):
                settle(db, marker, {}, True, first)
        confirm.assert_called_once()


if __name__ == "__main__":
    unittest.main()

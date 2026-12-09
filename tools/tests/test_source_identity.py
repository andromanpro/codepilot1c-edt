import hashlib
import sys
from pathlib import Path
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import source_identity as codec


class SourceIdentityTests(unittest.TestCase):
    def setUp(self):
        self.leaves = {name: (len(data), hashlib.sha256(data).hexdigest())
                       for name, data in {"src/Я.bsl": b"AAAA", "src/A.bsl": b"BBBB", ".project": b""}.items()}

    def test_cross_language_vector(self):
        self.assertEqual("f15635232e9638f034e6b9d1aef6fe4495b396bff1e420f465f6f4861f1a678d", codec.identity(self.leaves)["sha256"])
        self.assertEqual("ce596eb3137c09d992b97a28cca6c78c18efffac2ecdf21e598743db2a40aad8", codec.identity(self.leaves, ["src/A.bsl"])["sha256"])

    def test_managed_edt_cross_language_vectors(self):
        leaves = {
            "src/Probe.bsl": (5, "a" * 64),
            "src/Other.bsl": (5, "b" * 64),
            ".project": (20, "c" * 64),
            "src/\U0001f9ea.bsl": (8, "d" * 64),
            "src/\ue001.bsl": (8, "e" * 64),
        }
        full = codec.identity(leaves, source_format=codec.EDT_FORMAT)
        protected = codec.identity(leaves, ["src/Other.bsl", "src/\ue001.bsl"], source_format=codec.EDT_FORMAT)
        self.assertEqual("77bf1198aad1ed5d844554d19975e7fbe09dcdf0ae89db18d45f55a564797ae0", full["sha256"])
        self.assertEqual("b96dfa4aaaed54e3685d51a6d1fdca38599399335197a7e7d4d924c82efc243b", protected["sha256"])

    def test_iteration_order_is_irrelevant(self):
        self.assertEqual(codec.identity(self.leaves), codec.identity(dict(reversed(list(self.leaves.items())))))

    def test_scope_is_part_of_identity_even_for_absent_exclusion(self):
        self.assertNotEqual(codec.identity(self.leaves), codec.identity(self.leaves, ["src/Absent.bsl"]))

    def test_rejects_bad_paths_and_scopes(self):
        for name in ("../escape", "/absolute", "src/./x", "src//x", "src/x\0", "C:x", "src\\x", "src/\ud800"):
            with self.subTest(name=repr(name)), self.assertRaises((ValueError, UnicodeError)):
                codec.path_bytes(name)
        for omitted in (["src/Z", "src/A"], ["src/A", "src/A"]):
            with self.assertRaises(ValueError):
                codec.identity(self.leaves, omitted)

    def test_validates_full_scope_and_format(self):
        codec.validate(codec.identity(self.leaves), full=True)
        with self.assertRaises(ValueError):
            codec.validate(codec.identity(self.leaves, ["src/A.bsl"]), full=True)
        wrong = {**codec.identity(self.leaves), "format": "source-stream-sha256-v1"}
        with self.assertRaises(ValueError):
            codec.validate(wrong)

    def test_edt_identity_retains_its_mode_in_assignment_fields(self):
        value = {"format": codec.EDT_FORMAT, "sha256": "a" * 64, "scope": codec.scope()}
        receipt = {"complete": True, "source_identity": value, "verification_mode": "edt_managed"}
        self.assertEqual({"initial_source_identity": value}, codec.fields(receipt, initial=True))
        self.assertEqual({"source_identity": value}, codec.fields(receipt))
        self.assertNotEqual(codec.FORMAT, value["format"])


if __name__ == "__main__":
    unittest.main()

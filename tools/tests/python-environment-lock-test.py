"""Offline package-lock and embedded Python probe contract checks."""

import ast
from contextlib import redirect_stdout
import importlib.metadata
import io
import json
from pathlib import Path
import re
import sys
import types
import unittest
from unittest import mock


ROOT = Path(__file__).resolve().parents[2]
SERVICE = ROOT / "bundles/com.codepilot1c.core/src/com/codepilot1c/core/edt/development/PythonEnvironmentService.java"
LOCK = ROOT / "bundles/com.codepilot1c.core/resources/test-client/python-requirements.lock"
EXPECTED = {"pywin32": "312", "cryptography": "50.0.2", "cffi": "2.1.1", "pycparser": "3.12", "psutil": "7.2.2",
            "pydantic": "2.14.1", "pydantic_core": "2.50.1", "annotated-types": "0.8.0",
            "typing-extensions": "4.16.0", "typing-inspection": "0.4.4", "PyYAML": "6.0.3", "pillow": "12.3.0"}
PSUTIL_WINDOWS_ABI3_SHA256 = "eb7e81434c8d223ec4a219b5fc1c47d0417b12be7ea866e24fb5ad6e84b3d988"


def probe_source():
    content = SERVICE.read_text(encoding="utf-8")
    return re.search(r'static final String PROBE="""\n(.*?)\n""";', content, re.S).group(1)


def dependencies():
    modules = {}
    for name in ["win32api", "pythoncom", "win32com", "win32com.client", "cryptography", "cryptography.hazmat",
                 "cryptography.hazmat.primitives", "cryptography.hazmat.primitives.ciphers",
                 "cryptography.hazmat.primitives.ciphers.aead", "cffi", "pycparser", "psutil", "pydantic", "yaml", "PIL"]:
        module = types.ModuleType(name)
        module.__path__ = []
        modules[name] = module
    modules["win32com"].client = modules["win32com.client"]
    modules["cryptography.hazmat.primitives.ciphers.aead"].AESGCM = types.SimpleNamespace(generate_key=lambda bit_length: bytes(bit_length // 8))
    current = types.SimpleNamespace(is_running=mock.Mock(return_value=True), create_time=mock.Mock(return_value=1))
    modules["psutil"].Process = mock.Mock(return_value=current)
    return modules, current


class PythonEnvironmentLockTests(unittest.TestCase):
    def test_managed_package_projection_matches_the_exact_pinned_lock(self):
        content = SERVICE.read_text(encoding="utf-8")
        table = re.search(r'PACKAGES=Map.ofEntries\((.*?)\);', content, re.S).group(1)
        values = re.findall(r'"([^"]+)"', table)
        self.assertEqual(EXPECTED, dict(zip(values[::2], values[1::2])))
        actual = {}
        for line in LOCK.read_text(encoding="utf-8").splitlines():
            if not line or line.startswith("#"):
                continue
            match = re.fullmatch(r'([A-Za-z0-9_-]+)==([^ ]+)((?: --hash=sha256:[a-f0-9]{64})+)', line)
            self.assertIsNotNone(match, line)
            self.assertNotIn(match[1], actual)
            actual[match[1]] = match[2]
        self.assertEqual(EXPECTED, actual)

    def test_psutil_uses_the_official_standard_windows_x64_abi3_wheel_digest(self):
        line = next(line for line in LOCK.read_text(encoding="utf-8").splitlines() if line.startswith("psutil=="))
        self.assertEqual("psutil==7.2.2 --hash=sha256:" + PSUTIL_WINDOWS_ABI3_SHA256, line)

    def test_embedded_dependency_probe_checks_native_psutil_process_identity(self):
        tree = ast.parse(probe_source())
        imports = [alias.name for node in ast.walk(tree) if isinstance(node, ast.Import) for alias in node.names]
        self.assertIn("psutil", imports)
        attributes = [node.attr for node in ast.walk(tree) if isinstance(node, ast.Attribute)]
        self.assertIn("Process", attributes)
        self.assertIn("is_running", attributes)
        self.assertIn("create_time", attributes)

    def test_embedded_probe_imports_and_reports_all_pinned_dependencies(self):
        modules, current = dependencies()
        output = io.StringIO()
        with mock.patch.dict(sys.modules, modules), mock.patch.object(sys, "argv", ["probe", "dependencies"]), \
                mock.patch.object(importlib.metadata, "version", side_effect=EXPECTED.__getitem__), redirect_stdout(output):
            exec(compile(probe_source(), "<managed-python-probe>", "exec"), {})
        self.assertEqual(EXPECTED, json.loads(output.getvalue())["packages"])
        modules["psutil"].Process.assert_called_once_with()
        current.is_running.assert_called_once_with()
        current.create_time.assert_called_once_with()

    def test_missing_psutil_fails_the_dependency_probe(self):
        modules, _ = dependencies()
        original_import = __import__

        def without_psutil(name, *arguments, **keywords):
            if name == "psutil":
                raise ModuleNotFoundError("psutil")
            return original_import(name, *arguments, **keywords)

        with mock.patch.dict(sys.modules, modules), mock.patch.object(sys, "argv", ["probe", "dependencies"]), \
                mock.patch("builtins.__import__", side_effect=without_psutil), self.assertRaises(ModuleNotFoundError):
            exec(compile(probe_source(), "<managed-python-probe>", "exec"), {})

    def test_base_interpreter_probe_does_not_require_installed_dependencies(self):
        original_import = __import__

        def without_psutil(name, *arguments, **keywords):
            if name == "psutil":
                raise AssertionError("Base interpreter discovery must not import psutil")
            return original_import(name, *arguments, **keywords)

        output = io.StringIO()
        with mock.patch.object(sys, "argv", ["probe"]), mock.patch("builtins.__import__", side_effect=without_psutil), redirect_stdout(output):
            exec(compile(probe_source(), "<managed-python-probe>", "exec"), {})
        self.assertNotIn("packages", json.loads(output.getvalue()))


if __name__ == "__main__":
    unittest.main(verbosity=2)

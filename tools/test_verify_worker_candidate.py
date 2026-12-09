"""Reusing a product receipt requires unchanged artifacts and all declared verification sources."""

import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from artifact_inputs import (EDT_BUNDLE_INDEX, edt_sdk_classpath, file_sha256,
                             product_classpath, require_toolchain_homes, toolchain_input_paths,
                             validate_toolchain)

spec = importlib.util.spec_from_file_location("candidate", Path(__file__).with_name("verify-worker-candidate.py"))
candidate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(candidate)


class CandidateTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.artifact = self.root / "core.jar"
        self.artifact.write_bytes(b"exact artifact")
        self.product = self.root / "bundles/com.codepilot1c.core/src/Main.java"
        self.test = self.root / "bundles/com.codepilot1c.core.tests/src/ExampleTest.java"
        self.resource = self.root / "bundles/com.codepilot1c.core/resources/existing.txt"
        build_names = [
            "tools/build-agent-bridge.py", "tools/package-agent-bridge.py",
            "tools/validation_process.py", "tools/manifest_requirements.py",
            "tools/artifact_inputs.py", "agent-bridge/source-includes.txt", "tools/run-vanessa-debug.ps1",
            "LICENSE", "THIRD_PARTY_NOTICES.md", "tools/worker-pilot/external_codex_worker.py",
            "tools/worker-pilot/codex_appserver.py",
            "bundles/com.codepilot1c.core/META-INF/MANIFEST.MF", "bundles/com.codepilot1c.core/plugin.xml",
            "bundles/com.codepilot1c.ui/META-INF/MANIFEST.MF", "bundles/com.codepilot1c.ui/plugin.xml",
        ]
        test_names = ["tools/RuntimeArtifactTestRunner.java", "agent-bridge/test-suite.txt",
                      "tools/test-agent-bridge.py", "tools/validation_process.py", "tools/artifact_inputs.py"]
        for file in [self.product, self.test, self.resource, *[self.root / name for name in build_names + test_names]]:
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(b"fixture")
        (self.root / "agent-bridge/source-includes.txt").write_text(
            "bundles/com.codepilot1c.core/src/Main.java\n", encoding="utf-8")
        self.metadata = {"artifacts": [str(self.artifact)], "extra_bundles": [],
                         "build_input_hashes": {str(file): candidate.sha(file)
                                                for file in [self.product, self.resource,
                                                             *[self.root / name for name in build_names]]}}
        self.receipt = self.root / "receipt.json"
        self.document = {"status": "passed", "tests_passed": 1, "tests_failed": 0,
                         "product_boundary_passed": True,
                         "artifact_hashes": {str(self.artifact): candidate.sha(self.artifact)},
                         "test_source_hashes": {str(file): candidate.sha(file)
                                                for file in [self.test, *[self.root / name for name in test_names]]}}
        self.save_receipt()
        root_patch = patch.object(candidate, "ROOT", self.root, create=True)
        root_patch.start()
        self.addCleanup(root_patch.stop)

    def save_receipt(self):
        self.receipt.write_text(json.dumps(self.document), encoding="utf-8")

    def validate(self):
        return candidate.validate_product_receipt(self.metadata, self.receipt)

    def test_toolchain_inventory_rejects_binary_and_directory_changes(self):
        edt, java = self.root / "edt", self.root / "java"
        index = edt / EDT_BUNDLE_INDEX
        index.parent.mkdir(parents=True)
        index.write_text("sdk,1.0,plugins/sdk.jar,4,false\nfolder,1.0,plugins/folder,4,false\n", encoding="utf-8")
        bundle = edt / "plugins/sdk.jar"
        directory_file = edt / "plugins/folder/module.class"
        for path in (bundle, directory_file, java / "bin/java.exe", java / "bin/javac.exe",
                     java / "release", java / "lib/modules", java / "lib/ct.sym"):
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(b"fixture")
        sdk = edt_sdk_classpath(edt)
        self.metadata["classpath"] = product_classpath(self.root, sdk, [])
        self.metadata["toolchain"] = {"edt_home": str(edt), "java_home": str(java),
                                      "input_hashes": {str(file): file_sha256(file)
                                                       for file in toolchain_input_paths(edt, java, sdk)}}
        validate_toolchain(self.root, self.metadata)
        require_toolchain_homes(self.metadata, edt, java)
        with self.assertRaisesRegex(ValueError, "homes differ"):
            require_toolchain_homes(self.metadata, edt, self.root / "other-java")
        for path in (bundle, directory_file, java / "lib/modules", index):
            with self.subTest(path=path):
                original = path.read_bytes()
                path.write_bytes(original + b"\n")
                with self.assertRaisesRegex(ValueError, "toolchain inputs changed"):
                    validate_toolchain(self.root, self.metadata)
                path.write_bytes(original)
        directory_file.with_name("added.class").write_bytes(b"new")
        with self.assertRaisesRegex(ValueError, "inventory changed"):
            validate_toolchain(self.root, self.metadata)

    def test_reuse_checks_artifact_and_test_source_identity(self):
        self.validate()
        self.document["test_selection"] = "focused"
        self.save_receipt()
        with self.assertRaisesRegex(ValueError, "successful product receipt"):
            self.validate()
        self.document["test_selection"] = "full"
        self.save_receipt()
        self.test.write_bytes(b"changed test")
        with self.assertRaises(ValueError):
            self.validate()
        self.test.write_bytes(b"fixture")
        self.artifact.write_bytes(b"changed artifact")
        with self.assertRaises(ValueError):
            self.validate()

    def test_python_bytecode_does_not_change_the_resource_inventory(self):
        generated = self.resource.parent / "__pycache__"
        generated.mkdir()
        (generated / "worker.cpython-314.pyc").write_bytes(b"generated")
        self.resource.with_name("legacy.pyo").write_bytes(b"generated")
        self.validate()

    def test_added_product_java_requires_a_new_build(self):
        self.product.with_name("Added.java").write_bytes(b"new product")
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_added_test_java_requires_new_verification(self):
        self.test.with_name("AddedTest.java").write_bytes(b"new test")
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_deleted_product_java_is_reported_as_an_inventory_change(self):
        self.product.unlink()
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_deleted_test_java_is_reported_as_an_inventory_change(self):
        self.test.unlink()
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_new_packaged_resource_requires_a_new_build(self):
        self.resource.with_name("added.txt").write_bytes(b"new resource")
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_deleted_packaged_resource_is_reported_as_an_inventory_change(self):
        self.resource.unlink()
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_missing_build_inventory_refuses_reuse(self):
        self.metadata.pop("build_input_hashes")
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_nested_packaged_inputs_require_a_new_build(self):
        for bundle in ["core", "ui"]:
            for folder in ["OSGI-INF", "schema", "resources", "skills", "icons", "web", "lib", "src"]:
                with self.subTest(bundle=bundle, folder=folder):
                    suffix = {"src": ".properties", "lib": ".jar"}.get(folder, ".txt")
                    file = self.root / "bundles" / ("com.codepilot1c." + bundle) / folder / "nested" / ("added" + suffix)
                    file.parent.mkdir(parents=True, exist_ok=True)
                    file.write_bytes(b"new packaged input")
                    try:
                        with self.assertRaisesRegex(ValueError, "inventory"):
                            self.validate()
                    finally:
                        file.unlink()
        self.validate()

    def test_resource_content_change_requires_a_new_build(self):
        self.resource.write_bytes(b"changed resource")
        with self.assertRaisesRegex(ValueError, "build inputs changed"):
            self.validate()

    def test_renamed_resource_requires_a_new_build(self):
        self.resource.rename(self.resource.with_name("renamed.txt"))
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def add_extra_bundle(self):
        directory = self.root / "target-plugins"
        directory.mkdir()
        file = directory / "existing.jar"
        file.write_bytes(b"dependency")
        digest = candidate.sha(file)
        self.metadata["extra_bundles"] = [{"path": str(file), "sha256": digest}]
        self.metadata["extra_bundles_directory"] = str(directory)
        self.metadata["build_input_hashes"][str(file)] = digest
        self.validate()
        return file

    def test_extra_bundle_addition_requires_a_new_build(self):
        file = self.add_extra_bundle()
        file.with_name("added.jar").write_bytes(b"new dependency")
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_extra_bundle_deletion_requires_a_new_build(self):
        self.add_extra_bundle().unlink()
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_extra_bundle_content_change_requires_a_new_build(self):
        self.add_extra_bundle().write_bytes(b"changed dependency")
        with self.assertRaisesRegex(ValueError, "build inputs changed"):
            self.validate()

    def test_empty_recorded_dependency_directory_is_still_checked(self):
        directory = self.root / "target-plugins"
        directory.mkdir()
        self.metadata["extra_bundles_directory"] = str(directory)
        self.validate()
        (directory / "added.jar").write_bytes(b"new dependency")
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_old_receipt_dependency_directory_is_inferred(self):
        file = self.add_extra_bundle()
        self.metadata.pop("extra_bundles_directory")
        self.validate()
        file.with_name("added.jar").write_bytes(b"new dependency")
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()

    def test_missing_required_build_input_is_reported_as_an_inventory_change(self):
        (self.root / "tools/worker-pilot/codex_appserver.py").unlink()
        with self.assertRaisesRegex(ValueError, "inventory"):
            self.validate()


if __name__ == "__main__":
    unittest.main()

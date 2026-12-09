import hashlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET
import zipfile

specification = importlib.util.spec_from_file_location("worker_package", Path(__file__).parents[1] / "verify-worker-package.py")
module = importlib.util.module_from_spec(specification)
specification.loader.exec_module(module)


def zipped(name, payload):
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w") as archive:
        archive.writestr(name, payload)
    return output.getvalue()


class WorkerPackageTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.version = "1.4.0.fixture"
        self.artifacts = []
        self.entries = {}
        hashes = {}
        for name in ["com.codepilot1c.core", "com.codepilot1c.ui"]:
            file = self.root / (name + "_" + self.version + ".jar")
            data = zipped("META-INF/MANIFEST.MF", "Bundle-SymbolicName: " + name + "\nBundle-Version: " + self.version + "\n")
            if name == "com.codepilot1c.core":
                output = io.BytesIO(data)
                with zipfile.ZipFile(output, "a") as bundle:
                    bundle.writestr("plugin.xml", b'<plugin><extension id="headless" point="org.eclipse.core.runtime.applications"><application><run class="com.codepilot1c.core.internal.HeadlessApplication"/></application></extension></plugin>')
                    bundle.writestr("com/codepilot1c/core/internal/HeadlessApplication.class", b"fixture class identity")
                data = output.getvalue()
            file.write_bytes(data)
            self.artifacts.append(str(file))
            hashes[str(file)] = hashlib.sha256(data).hexdigest()
            self.entries["plugins/" + file.name] = data
        feature = ET.Element("feature", id="com.codepilot1c.feature", version=self.version)
        for name in ["com.codepilot1c.core", "com.codepilot1c.ui"]:
            ET.SubElement(feature, "plugin", id=name, version=self.version)
        self.entries["features/com.codepilot1c.feature_" + self.version + ".jar"] = zipped("feature.xml", ET.tostring(feature))
        content = ET.Element("repository")
        units = ET.SubElement(content, "units")
        for name in ["com.codepilot1c.core", "com.codepilot1c.ui", "com.codepilot1c.feature.feature.jar", "com.codepilot1c.feature.feature.group"]:
            ET.SubElement(units, "unit", id=name, version=self.version)
        self.entries["content.jar"] = zipped("content.xml", ET.tostring(content))
        repository = ET.Element("repository")
        artifacts = ET.SubElement(repository, "artifacts")
        for classifier, name in [("osgi.bundle", "com.codepilot1c.core"), ("osgi.bundle", "com.codepilot1c.ui"),
                                 ("org.eclipse.update.feature", "com.codepilot1c.feature")]:
            ET.SubElement(artifacts, "artifact", classifier=classifier, id=name, version=self.version)
        self.entries["artifacts.jar"] = zipped("artifacts.xml", ET.tostring(repository))
        self.product = self.root / "product.json"
        self.runtime = self.root / "runtime.json"
        self.product_data = {"status": "passed", "product_boundary_passed": True, "tests_passed": 1,
                             "tests_failed": 0, "artifact_hashes": hashes}
        self.runtime_data = {"status": "passed", "tests_passed": 1, "original_runtime_classes_on_classpath": False,
                             "core": self.artifacts[0], "core_sha256": hashes[self.artifacts[0]]}
        (self.root / "build.json").write_text(json.dumps({"version": self.version, "artifacts": self.artifacts}), encoding="utf-8")
        self.save()

    def save(self):
        self.product.write_text(json.dumps(self.product_data), encoding="utf-8")
        self.runtime.write_text(json.dumps(self.runtime_data), encoding="utf-8")
        with zipfile.ZipFile(self.root / ("edt-agent-bridge-" + self.version + "-update-site.zip"), "w") as archive:
            for name, payload in self.entries.items():
                archive.writestr(name, payload)

    def test_accepts_exact_tested_package(self):
        self.assertEqual("passed", module.verify(self.root, self.product, self.runtime)["status"])

    def test_rejects_focused_tests_as_complete_product_acceptance(self):
        self.product_data["test_selection"] = "focused"
        self.save()
        with self.assertRaisesRegex(ValueError, "did not pass"):
            module.verify(self.root, self.product, self.runtime)

    def test_rejects_unexplained_skip_in_an_otherwise_successful_report(self):
        junit = self.root / "product-junit.json"
        junit.write_text(json.dumps({"tests_skipped": 1, "skipped": [
            {"test": "launchesBuyer(PrivateFixture)", "reason": "missing setup"}
        ]}), encoding="utf-8")
        self.product_data.update(tests_skipped=1, junit_report=str(junit))
        self.save()
        with self.assertRaisesRegex(ValueError, "Unapproved qualification skip"):
            module.verify(self.root, self.product, self.runtime)

    def add_target_dependency(self):
        name = "org.eclipse.tm.terminal.control"
        version = "5.6.0.fixture"
        file = self.root / (name + "_" + version + ".jar")
        data = zipped("META-INF/MANIFEST.MF", "Bundle-SymbolicName: " + name + "\nBundle-Version: " + version + "\n")
        file.write_bytes(data)
        self.entries["plugins/" + file.name] = data
        metadata_path = self.root / "build.json"
        metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
        metadata["extra_bundles"] = [{"path": str(file), "sha256": hashlib.sha256(data).hexdigest()}]
        metadata_path.write_text(json.dumps(metadata), encoding="utf-8")
        feature_path = "features/com.codepilot1c.feature_" + self.version + ".jar"
        with zipfile.ZipFile(io.BytesIO(self.entries[feature_path])) as feature:
            definition = ET.fromstring(feature.read("feature.xml"))
        ET.SubElement(definition, "plugin", id=name, version=version)
        self.entries[feature_path] = zipped("feature.xml", ET.tostring(definition))
        with zipfile.ZipFile(io.BytesIO(self.entries["content.jar"])) as archive:
            content = ET.fromstring(archive.read("content.xml"))
        ET.SubElement(content.find("units"), "unit", id=name, version=version)
        self.entries["content.jar"] = zipped("content.xml", ET.tostring(content))
        with zipfile.ZipFile(io.BytesIO(self.entries["artifacts.jar"])) as archive:
            artifacts = ET.fromstring(archive.read("artifacts.xml"))
        ET.SubElement(artifacts.find("artifacts"), "artifact", classifier="osgi.bundle", id=name, version=version)
        self.entries["artifacts.jar"] = zipped("artifacts.xml", ET.tostring(artifacts))
        self.save()
        return file

    def test_verifies_the_compiled_target_dependency_bytes_and_identity(self):
        file = self.add_target_dependency()
        result = module.verify(self.root, self.product, self.runtime)
        self.assertEqual("org.eclipse.tm.terminal.control", result["dependency_bundles"][0]["symbolic_name"])
        self.assertEqual("5.6.0.fixture", result["dependency_bundles"][0]["version"])
        file.write_bytes(b"changed dependency")
        with self.assertRaisesRegex(ValueError, "target dependency differs"):
            module.verify(self.root, self.product, self.runtime)

    def test_rejects_a_dependency_missing_from_p2_units(self):
        self.add_target_dependency()
        with zipfile.ZipFile(io.BytesIO(self.entries["content.jar"])) as archive:
            content = ET.fromstring(archive.read("content.xml"))
        units = content.find("units")
        units.remove(next(unit for unit in units if unit.get("id") == "org.eclipse.tm.terminal.control"))
        self.entries["content.jar"] = zipped("content.xml", ET.tostring(content))
        self.save()
        with self.assertRaisesRegex(ValueError, "dependency units"):
            module.verify(self.root, self.product, self.runtime)

    def test_delivery_state_requires_the_native_osgi_import(self):
        file = Path(self.artifacts[0])
        original = file.read_bytes()
        for imported in [False, True]:
            output = io.BytesIO()
            with zipfile.ZipFile(io.BytesIO(original)) as source, zipfile.ZipFile(output, "w") as target:
                for name in source.namelist():
                    content = source.read(name)
                    if name == "META-INF/MANIFEST.MF" and imported:
                        content += b"Import-Package: com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2\n"
                    target.writestr(name, content)
                target.writestr("com/codepilot1c/core/edt/runtime/EdtDeliveryStateService.class", b"fixture identity")
            data = output.getvalue()
            file.write_bytes(data)
            self.entries["plugins/" + file.name] = data
            digest = hashlib.sha256(data).hexdigest()
            self.product_data["artifact_hashes"][str(file)] = digest
            self.runtime_data["core_sha256"] = digest
            self.save()
            if imported:
                self.assertEqual("passed", module.verify(self.root, self.product, self.runtime)["status"])
            else:
                with self.assertRaisesRegex(ValueError, "OSGi package import"):
                    module.verify(self.root, self.product, self.runtime)

    def test_requires_the_exact_bsl_snippet_receiver(self):
        file = Path(self.artifacts[0])
        original = file.read_bytes()
        receiver = "resources/yaxunit/CodePilotSnippetReceiver.bsl"
        source = Path(module.__file__).resolve().parent.parent / "bundles/com.codepilot1c.core" / receiver
        expected = source.read_bytes()
        metadata_path = self.root / "build.json"
        metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
        metadata["build_input_hashes"] = {str(source): hashlib.sha256(expected).hexdigest()}
        metadata_path.write_text(json.dumps(metadata), encoding="utf-8")

        for payload in (None, b"different receiver", expected):
            with self.subTest(receiver_present=payload is not None, receiver_matches=payload == expected):
                output = io.BytesIO(original)
                with zipfile.ZipFile(output, "a") as bundle:
                    bundle.writestr("com/codepilot1c/core/tools/workspace/RunBslSnippetTool.class", b"fixture identity")
                    if payload is not None:
                        bundle.writestr(receiver, payload)
                data = output.getvalue()
                file.write_bytes(data)
                self.entries["plugins/" + file.name] = data
                checksum = hashlib.sha256(data).hexdigest()
                self.product_data["artifact_hashes"][str(file)] = checksum
                self.runtime_data["core_sha256"] = checksum
                self.save()
                if payload == expected:
                    self.assertEqual("passed", module.verify(self.root, self.product, self.runtime)["status"])
                else:
                    with self.assertRaisesRegex(ValueError, "Packaged BSL snippet receiver"):
                        module.verify(self.root, self.product, self.runtime)

    def test_rejects_plugin_bytes_changed_in_the_archive(self):
        self.entries["plugins/" + Path(self.artifacts[0]).name] += b"changed"
        self.save()
        with self.assertRaisesRegex(ValueError, "differs"):
            module.verify(self.root, self.product, self.runtime)

    def test_rejects_a_runtime_receipt_from_another_core(self):
        self.runtime_data["core_sha256"] = "0" * 64
        self.save()
        with self.assertRaisesRegex(ValueError, "different core"):
            module.verify(self.root, self.product, self.runtime)

    def test_rejects_a_core_without_the_registered_headless_application(self):
        file = Path(self.artifacts[0])
        output = io.BytesIO()
        with zipfile.ZipFile(io.BytesIO(file.read_bytes())) as source, zipfile.ZipFile(output, "w") as target:
            for name in source.namelist():
                target.writestr(name, b"<plugin/>" if name == "plugin.xml" else source.read(name))
        data = output.getvalue()
        file.write_bytes(data)
        self.entries["plugins/" + file.name] = data
        checksum = hashlib.sha256(data).hexdigest()
        self.product_data["artifact_hashes"][str(file)] = checksum
        self.runtime_data["core_sha256"] = checksum
        self.save()
        with self.assertRaisesRegex(ValueError, "headless application"):
            module.verify(self.root, self.product, self.runtime)

    def test_rejects_empty_tests_and_stale_p2_metadata(self):
        self.product_data["tests_passed"] = 0
        self.save()
        with self.assertRaisesRegex(ValueError, "did not pass"):
            module.verify(self.root, self.product, self.runtime)
        self.product_data["tests_passed"] = 1
        self.entries["content.jar"] = zipped("content.xml", b"<repository><units/></repository>")
        self.save()
        with self.assertRaisesRegex(ValueError, "Published p2 units"):
            module.verify(self.root, self.product, self.runtime)


if __name__ == "__main__":
    unittest.main()

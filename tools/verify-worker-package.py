"""Verify a worker p2 archive against its exact product and runtime test receipts."""

import argparse
import hashlib
import io
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
import zipfile

from artifact_inputs import (build_input_paths, extra_bundle_paths, file_sha256, product_sources,
                             test_input_paths, validate_input_hashes, validate_toolchain)

ROOT = Path(__file__).resolve().parent.parent
PLATFORM_SKIPS = {
    **{name + "(com.codepilot1c.core.filesystem.AnchoredUnixReadTest)": "requires actual Linux/macOS descriptors"
       for name in ("changedCurrentFileKeyFailsInsideRealDescriptorTraversal",
                    "staleErrnoDoesNotRejectOrLeakSuccessfullyOpenedDescriptor",
                    "errnoMappingIsDeterministicByFailureClass",
                    "nullCurrentFileKeyFailsInsideRealDescriptorTraversal",
                    "descriptorsAreClosedAfterRepeatedHardLinkRejection")},
    "accessFailureOnPrimaryDoesNotTriggerSilentBackupRecovery(com.codepilot1c.core.gsd.GsdStateStoreTest)":
        "requires POSIX permissions",
    "macOsX86_64RosettaReadsGsdStateThroughNativeInode64Identity(com.codepilot1c.core.gsd.GsdStateStoreTest)":
        "requires a macOS x86_64 JVM (native Intel or Rosetta)",
    **{name + "(com.codepilot1c.runtime.config.RuntimeConfigurationLoaderTest)":
       "POSIX permissions unavailable: got: <java.lang.UnsupportedOperationException>, expected: null"
       for name in ("rejectsTooBroadSecretPermissionsWhenPosixIsAvailable",
                    "rejectsGroupWritableConfigAndUnsafeDefaultParentWhenPosixIsAvailable")},
}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def verified_skips(receipt):
    count = receipt.get("tests_skipped", 0)
    if not receipt.get("junit_report") and not count:
        return []
    report = json.loads(Path(receipt["junit_report"]).read_text(encoding="utf-8"))
    skipped = report.get("skipped", [])
    if count != report["tests_skipped"] or count != len(skipped) or len({item["test"] for item in skipped}) != count:
        raise ValueError("Qualification skip count differs from its primary JUnit report")
    for item in skipped:
        if PLATFORM_SKIPS.get(item["test"]) != item["reason"]:
            raise ValueError("Unapproved qualification skip: " + item["test"])
    return skipped


def verify(build, product_report, runtime_report):
    build_receipt = build / "build.json"
    metadata = json.loads(build_receipt.read_text(encoding="utf-8"))
    product = json.loads(product_report.read_text(encoding="utf-8"))
    runtime = json.loads(runtime_report.read_text(encoding="utf-8"))
    if (product.get("status") != "passed" or not product.get("product_boundary_passed")
            or product.get("test_selection", "full") != "full"
            or product.get("tests_passed", 0) < 1 or product.get("tests_failed", 1)
            or runtime.get("status") != "passed" or runtime.get("tests_passed", 0) < 1
            or runtime.get("original_runtime_classes_on_classpath") is not False):
        raise ValueError("Exact artifact tests did not pass")
    product_skips = verified_skips(product)
    runtime_skips = [item for module in runtime.get("modules", []) for item in verified_skips(module)]
    if len(runtime_skips) != runtime.get("tests_skipped", 0):
        raise ValueError("Runtime qualification skip count differs from its module evidence")
    if "toolchain" in metadata:
        validate_input_hashes(metadata["build_input_hashes"],
                              build_input_paths(ROOT, product_sources(ROOT), extra_bundle_paths(metadata)),
                              "Product build")
        validate_input_hashes(product["test_source_hashes"], test_input_paths(ROOT), "Product verification")
        validate_toolchain(ROOT, metadata)
        provenance = "project_and_toolchain_inputs_verified"
    else:
        for name, expected_hash in metadata.get("build_input_hashes", {}).items():
            if file_sha256(Path(name)) != expected_hash:
                raise ValueError("Product build inputs changed")
        provenance = "declared_project_inputs_only"
    if set(metadata["artifacts"]) != set(product["artifact_hashes"]):
        raise ValueError("Product receipt identifies a different artifact set")
    version = metadata["version"]
    archive = build / ("edt-agent-bridge-" + version + "-update-site.zip")
    entries = []
    dependency_entries = []
    dependency_versions = {}
    expected = set()
    symbolic_names = set()
    with zipfile.ZipFile(archive) as package:
        for path in metadata["artifacts"]:
            file = Path(path)
            relative = "plugins/" + file.name
            data = package.read(relative)
            expected.add(relative)
            checksum = digest(data)
            if checksum != product["artifact_hashes"][path] or checksum != digest(file.read_bytes()):
                raise ValueError("Packaged plugin differs from its tested artifact")
            with zipfile.ZipFile(io.BytesIO(data)) as bundle:
                text = bundle.read("META-INF/MANIFEST.MF").decode("utf-8").replace("\r\n", "\n").replace("\n ", "")
                headers = dict(line.split(": ", 1) for line in text.splitlines() if ": " in line)
                if headers.get("Bundle-SymbolicName", "").split(";", 1)[0] == "com.codepilot1c.core":
                    if "com/codepilot1c/core/tools/workspace/RunBslSnippetTool.class" in bundle.namelist():
                        receiver = "resources/yaxunit/CodePilotSnippetReceiver.bsl"
                        source = Path(__file__).resolve().parent.parent / "bundles/com.codepilot1c.core" / receiver
                        expected_hash = metadata.get("build_input_hashes", {}).get(str(source))
                        if (expected_hash is None or receiver not in bundle.namelist()
                                or digest(bundle.read(receiver)) != expected_hash):
                            raise ValueError("Packaged BSL snippet receiver differs from the recorded build input")
                    if "com/codepilot1c/core/edt/runtime/EdtDeliveryStateService.class" in bundle.namelist():
                        imports = {entry.strip().split(";", 1)[0] for entry in headers.get("Import-Package", "").split(",")}
                        if "com._1c.g5.v8.dt.platform.services.core.infobases.sync.v2" not in imports:
                            raise ValueError("Native delivery state requires its OSGi package import")
                    descriptor = ET.fromstring(bundle.read("plugin.xml"))
                    application = descriptor.find("./extension[@id='headless'][@point='org.eclipse.core.runtime.applications']/application/run")
                    if (application is None or application.get("class") != "com.codepilot1c.core.internal.HeadlessApplication"
                            or "com/codepilot1c/core/internal/HeadlessApplication.class" not in bundle.namelist()):
                        raise ValueError("Packaged headless application is unavailable")
            if headers.get("Bundle-Version") != version:
                raise ValueError("Packaged plugin version mismatch")
            symbolic_name = headers.get("Bundle-SymbolicName", "").split(";", 1)[0]
            if symbolic_name in symbolic_names:
                raise ValueError("Duplicate packaged plugin identity")
            symbolic_names.add(symbolic_name)
            if symbolic_name == "com.codepilot1c.core":
                if path != runtime["core"] or checksum != runtime["core_sha256"]:
                    raise ValueError("Runtime receipt identifies a different core")
            entries.append({"path": relative, "sha256": checksum})
        for dependency in metadata.get("extra_bundles", []):
            file = Path(dependency["path"])
            relative = "plugins/" + file.name
            data = package.read(relative)
            if digest(data) != dependency["sha256"] or digest(file.read_bytes()) != dependency["sha256"]:
                raise ValueError("Packaged target dependency differs from its compiled artifact")
            with zipfile.ZipFile(io.BytesIO(data)) as bundle:
                text = bundle.read("META-INF/MANIFEST.MF").decode("utf-8").replace("\r\n", "\n").replace("\n ", "")
                headers = dict(line.split(": ", 1) for line in text.splitlines() if ": " in line)
            name = headers["Bundle-SymbolicName"].split(";", 1)[0]
            dependency_version = headers["Bundle-Version"]
            if (name in symbolic_names or name in dependency_versions
                    or file.name != name + "_" + dependency_version + ".jar"):
                raise ValueError("Invalid target dependency identity")
            expected.add(relative)
            dependency_versions[name] = dependency_version
            dependency_entries.append({"path": relative, "sha256": dependency["sha256"],
                                       "symbolic_name": name, "version": dependency_version})
        actual = {name for name in package.namelist() if name.startswith("plugins/") and name.endswith(".jar")}
        if actual != expected:
            raise ValueError("Unexpected plugins in worker package")
        if symbolic_names != {"com.codepilot1c.core", "com.codepilot1c.ui"}:
            raise ValueError("Packaged core/UI identities mismatch")
        with zipfile.ZipFile(io.BytesIO(package.read("features/com.codepilot1c.feature_" + version + ".jar"))) as feature:
            definition = ET.fromstring(feature.read("feature.xml"))
        feature_plugins = {"com.codepilot1c.core": version, "com.codepilot1c.ui": version, **dependency_versions}
        if (definition.get("id") != "com.codepilot1c.feature" or definition.get("version") != version
                or len(definition.findall("plugin")) != len(feature_plugins)
                or {plugin.get("id"): plugin.get("version") for plugin in definition.findall("plugin")}
                    != feature_plugins):
            raise ValueError("Packaged feature/plugin identity mismatch")
        repositories = {}
        for name, xml in [("content.jar", "content.xml"), ("artifacts.jar", "artifacts.xml")]:
            with zipfile.ZipFile(io.BytesIO(package.read(name))) as repository:
                repositories[name] = ET.fromstring(repository.read(xml))
        units = {(unit.get("id"), unit.get("version")) for unit in repositories["content.jar"].findall("./units/unit")}
        expected_units = {"com.codepilot1c.core", "com.codepilot1c.ui", "com.codepilot1c.feature.feature.jar",
                          "com.codepilot1c.feature.feature.group"}
        if not {(name, version) for name in expected_units}.issubset(units):
            raise ValueError("Published p2 units do not match the worker version")
        if not set(dependency_versions.items()).issubset(units):
            raise ValueError("Published p2 dependency units are missing")
        artifacts = {(item.get("classifier"), item.get("id"), item.get("version"))
                     for item in repositories["artifacts.jar"].findall("./artifacts/artifact")}
        expected_artifacts = {("osgi.bundle", "com.codepilot1c.core", version), ("osgi.bundle", "com.codepilot1c.ui", version),
                              ("org.eclipse.update.feature", "com.codepilot1c.feature", version)}
        expected_artifacts.update(("osgi.bundle", name, value) for name, value in dependency_versions.items())
        if not expected_artifacts.issubset(artifacts):
            raise ValueError("Published p2 artifacts do not match the worker version")
    return {"status": "passed", "version": version, "archive": str(archive),
            "archive_sha256": digest(archive.read_bytes()), "bundles": entries, "dependency_bundles": dependency_entries,
            "product_report": str(product_report), "runtime_report": str(runtime_report),
            "build_receipt_sha256": file_sha256(build_receipt), "build_provenance": provenance,
            "product_tests_passed": product["tests_passed"], "runtime_tests_passed": runtime["tests_passed"],
            "product_tests_skipped": len(product_skips), "runtime_tests_skipped": len(runtime_skips),
            "platform_skips": {"product": product_skips, "runtime": runtime_skips},
            "scope": "Packaged artifact identity and unit/contract tests, application acceptance is separate"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", required=True, type=Path)
    parser.add_argument("--product-report", required=True, type=Path)
    parser.add_argument("--runtime-report", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    arguments = parser.parse_args()
    if arguments.output.exists():
        parser.error("The verification output already exists")
    result = {"status": "failed"}
    try:
        result = verify(arguments.build.resolve(), arguments.product_report.resolve(), arguments.runtime_report.resolve())
    except (ValueError, KeyError, OSError, zipfile.BadZipFile, ET.ParseError) as failure:
        result.update(error_type=type(failure).__name__, message=str(failure))
    arguments.output.parent.mkdir(parents=True, exist_ok=True)
    arguments.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: result[key] for key in ("status", "version", "archive_sha256", "error_type") if key in result}))
    return 0 if result["status"] == "passed" else 1


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    raise SystemExit(main())

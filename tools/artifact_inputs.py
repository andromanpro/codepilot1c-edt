"""Canonical input inventories shared by the product builder, tests and receipt verifier."""

import hashlib
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import url2pathname


RUNTIME_SOURCE_PATHS = [
    "runtime/codepilot-runtime-" + name + "/src/main/java"
    for name in ["kernel", "config", "provider", "mcp-client", "agent"]
]
PRODUCT_SOURCE_PATHS = ["bundles/com.codepilot1c.core/src", "bundles/com.codepilot1c.ui/src",
                        *RUNTIME_SOURCE_PATHS]
WORKER_CONTROLLER_PATHS = ["tools/worker-pilot/external_codex_worker.py", "tools/worker-pilot/codex_appserver.py"]
BUNDLE_RESOURCE_FOLDERS = ["OSGI-INF", "schema", "resources", "skills", "icons", "web"]
EDT_BUNDLE_INDEX = "configuration/org.eclipse.equinox.simpleconfigurator/bundles.info"


def file_sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def edt_sdk_classpath(edt):
    entries = []
    for line in (edt / EDT_BUNDLE_INDEX).read_text(encoding="utf-8-sig").splitlines():
        fields = line.split(",")
        if line.startswith("#") or len(fields) < 3 or fields[0].startswith("com.codepilot1c."):
            continue
        uri = fields[2]
        path = Path(url2pathname(urlsplit(uri).path)) if uri.startswith("file:") else edt / uri
        if path.exists():
            entries.append(path.resolve())
    if not entries:
        raise ValueError("No EDT target bundles found")
    return entries


def toolchain_input_paths(edt, java, sdk):
    paths = {edt / EDT_BUNDLE_INDEX, java / "release", java / "bin/java.exe",
             java / "bin/javac.exe", java / "lib/modules", java / "lib/ct.sym"}
    for entry in sdk:
        if entry.is_dir():
            paths.update(file for file in entry.rglob("*") if file.is_file())
        else:
            paths.add(entry)
    for folder in ("bin", "conf", "lib"):
        paths.update(file for file in (java / folder).rglob("*") if file.is_file())
    return paths


def product_classpath(root, sdk, extra_bundles):
    libraries = []
    for name in ("core", "ui"):
        folder = root / "bundles" / ("com.codepilot1c." + name) / "lib"
        libraries.extend(path.resolve() for path in sorted(folder.glob("*.jar"))
                         if path.name != "codepilot-runtime-kernel.jar")
    return list(map(str, [*sdk, *sorted(extra_bundles), *libraries]))


def require_toolchain_homes(metadata, edt, java):
    toolchain = metadata.get("toolchain")
    if toolchain is not None and (Path(toolchain["edt_home"]) != edt.resolve()
                                  or Path(toolchain["java_home"]) != java.resolve()):
        raise ValueError("EDT and Java homes differ from the recorded build toolchain")


def validate_toolchain(root, metadata):
    toolchain = metadata["toolchain"]
    edt, java = Path(toolchain["edt_home"]), Path(toolchain["java_home"])
    sdk = edt_sdk_classpath(edt)
    if metadata["classpath"] != product_classpath(root, sdk, extra_bundle_paths(metadata)):
        raise ValueError("Compiler classpath differs from the recorded build classpath")
    validate_input_hashes(toolchain["input_hashes"], toolchain_input_paths(edt, java, sdk), "Build toolchain")


def bundle_resources(bundle):
    return {file for folder in BUNDLE_RESOURCE_FOLDERS for file in (bundle / folder).rglob("*")
            if file.is_file() and file.suffix.casefold() not in {".pyc", ".pyo"}
            and "__pycache__" not in {part.casefold() for part in file.relative_to(bundle).parts}}


def bundle_source_resources(bundle):
    return {path for path in (bundle / "src").rglob("*")
            if path.suffix in {".properties", ".json"} and path.is_file()}


def product_sources(root):
    roots = [root / name for name in PRODUCT_SOURCE_PATHS]
    sources = []
    for name in (root / "agent-bridge/source-includes.txt").read_text(encoding="utf-8").splitlines():
        if not name or name.startswith("#"):
            continue
        file = (root / name).resolve()
        if not any(file.is_relative_to(base) for base in roots) or file.suffix != ".java" or not file.is_file():
            raise ValueError("Product source inventory contains an invalid entry: " + name)
        sources.append(file)
    actual = {file.resolve() for base in roots for file in base.rglob("*.java")}
    if actual != set(sources) or len(sources) != len(actual):
        raise ValueError("Product source inventory differs from agent-bridge/source-includes.txt")
    return sources


def build_input_paths(root, sources, extra_bundles):
    files = set(sources)
    files.update(root / name for name in [
        "tools/build-agent-bridge.py", "tools/package-agent-bridge.py",
        "tools/validation_process.py", "tools/manifest_requirements.py",
        "tools/artifact_inputs.py", "agent-bridge/source-includes.txt", "tools/run-vanessa-debug.ps1",
        "LICENSE", "THIRD_PARTY_NOTICES.md", *WORKER_CONTROLLER_PATHS,
    ])
    files.update(extra_bundles)
    for name in ["core", "ui"]:
        base = root / "bundles" / ("com.codepilot1c." + name)
        files.update([base / "META-INF/MANIFEST.MF", base / "plugin.xml"])
        files.update(bundle_resources(base))
        files.update(file for file in (base / "lib").rglob("*") if file.is_file())
        files.update(bundle_source_resources(base))
    missing = sorted(str(file) for file in files if not file.is_file())
    if missing:
        raise ValueError("Product build inventory has missing files: " + ", ".join(missing))
    return files


def extra_bundle_paths(metadata):
    directory = metadata.get("extra_bundles_directory")
    directories = {Path(directory)} if directory else {Path(entry["path"]).parent
                                                       for entry in metadata.get("extra_bundles", [])}
    if any(not path.is_dir() for path in directories):
        raise ValueError("Product build inventory has a missing dependency directory")
    return {file for path in directories for file in path.glob("*.jar") if file.is_file()}


def validate_input_hashes(recorded, current_paths, label):
    current = {str(file) for file in current_paths}
    if current != set(recorded):
        added = sorted(current - set(recorded))
        removed = sorted(set(recorded) - current)
        raise ValueError(f"{label} inventory changed; added={added}, removed={removed}")
    for name, digest in recorded.items():
        file = Path(name)
        if not file.is_file():
            raise ValueError(f"{label} inventory has a missing file: {name}")
        if file_sha256(file) != digest:
            raise ValueError(f"{label} inputs changed: {name}")


def test_input_paths(root):
    files = set((root / "bundles/com.codepilot1c.core.tests/src").rglob("*.java"))
    files.update(root / name for name in [
        "tools/RuntimeArtifactTestRunner.java", "agent-bridge/test-suite.txt",
        "tools/test-agent-bridge.py", "tools/validation_process.py", "tools/artifact_inputs.py",
    ])
    return files

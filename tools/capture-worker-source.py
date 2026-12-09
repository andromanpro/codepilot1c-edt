"""Measure one paired source capture from a verified product build, without starting EDT."""

import argparse
import hashlib
import importlib.util
import json
import locale
import os
from pathlib import Path
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET

from validation_process import JAVAC_LIMITS, JAVA_LIMITS, run, wait_for_memory


def identity(path):
    with path.open("rb") as stream:
        return {"path": str(path), "sha256": hashlib.file_digest(stream, "sha256").hexdigest()}


def write(path, value):
    temporary = path.with_name(path.name + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    os.replace(temporary, path)


def quote(value):
    value = str(value).replace("\\", "/")
    if any(character in value for character in ('"', '\n', '\r')):
        raise ValueError("Quotes and newlines are unsupported in Java argument values")
    return '"' + value + '"'


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, required=True)
    parser.add_argument("--product-report", type=Path, required=True)
    parser.add_argument("--java-home", type=Path, required=True)
    parser.add_argument("--project", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--expected-scope", type=Path)
    parser.add_argument("--exclude", action="append", default=[])
    parser.add_argument("--profile", required=True)
    parser.add_argument("--max-files", type=int, default=20000)
    parser.add_argument("--max-bytes", type=int, default=268435456)
    parser.add_argument("--max-file-bytes", type=int, default=16777216)
    parser.add_argument("--capture-timeout-seconds", type=int, default=120)
    parser.add_argument("--jfr", action="store_true", help="Record a local JFR CPU/GC/file-read profile without environment, command-line or process inventory events")
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    record = {"status": "starting", "model_calls": 0, "edt_processes_started": 0,
              "scope": "Single source-capture pilot. Product native delivery and comparative workload acceptance remain separate.",
              "driver": identity(Path(__file__))}
    write(output / "result.json", record)
    try:
        snapshots = output / "inputs"
        snapshots.mkdir()
        shutil.copyfile(Path(__file__), snapshots / Path(__file__).name)
        record["input_snapshots"] = [identity(snapshots / Path(__file__).name)]
        if record["input_snapshots"][0]["sha256"] != record["driver"]["sha256"]:
            raise RuntimeError("Pilot driver changed while freezing its inputs")
        if min(args.max_files, args.max_bytes, args.max_file_bytes, args.capture_timeout_seconds) <= 0:
            raise ValueError("Positive source-capture budgets are required")
        project = args.project.resolve(strict=True)
        if not (project / ".project").is_file():
            raise ValueError("An existing private EDT project is required")
        metadata_path = args.build.resolve(strict=True) / "build.json"
        metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
        spec = importlib.util.spec_from_file_location("candidate", Path(__file__).with_name("verify-worker-candidate.py"))
        candidate = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(candidate)
        candidate.validate_product_receipt(metadata, args.product_report.resolve(strict=True))
        record.update(build=identity(metadata_path), product_report=identity(args.product_report.resolve(strict=True)),
                      version=metadata["version"], project=str(project))
        classes = output / "classes"
        classes.mkdir()
        classpath = os.pathsep.join([str(classes), *metadata["artifacts"], *metadata["classpath"]])
        java = args.java_home.resolve(strict=True) / "bin"
        record["java"] = identity(java / "java.exe")
        record["compiler"] = identity(java / "javac.exe")
        helper = Path(__file__).with_name("SourceReceiptCapture.java")
        record["helper"] = identity(helper)
        shutil.copyfile(helper, snapshots / helper.name)
        record["input_snapshots"].append(identity(snapshots / helper.name))
        if record["input_snapshots"][-1]["sha256"] != record["helper"]["sha256"]:
            raise RuntimeError("Pilot Java helper changed while freezing its inputs")
        record["artifacts"] = [identity(Path(path)) for path in metadata["artifacts"]]
        record["memory_admission"] = wait_for_memory(4 * 1024**3)
        compile_arguments = output / "compile.args"
        compile_arguments.write_text("\n".join(["--release", "17", "-encoding", "UTF-8", "-classpath",
                                     quote(classpath), "-d", quote(classes), quote(helper)]), encoding="utf-8")
        record["status"] = "compiling"
        write(output / "result.json", record)
        with (output / "compile.log").open("wb") as log:
            run([str(java / "javac.exe"), *JAVAC_LIMITS, "@" + str(compile_arguments)],
                output / "compile-resources.json", stdout=log, stderr=subprocess.STDOUT, check=True, timeout=120)
        record["compile_arguments"] = identity(compile_arguments)
        record["compiled_helper"] = identity(classes / "SourceReceiptCapture.class")
        arguments = output / "capture.args"
        flags = ["-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                 "-Dcodepilot.sourceReceipt.profile=" + args.profile,
                 "-Dcodepilot.sourceReceipt.maxFiles=" + str(args.max_files),
                 "-Dcodepilot.sourceReceipt.maxBytes=" + str(args.max_bytes),
                 "-Dcodepilot.sourceReceipt.maxFileBytes=" + str(args.max_file_bytes),
                 "-Dcodepilot.sourceReceipt.captureTimeoutMs=" + str(args.capture_timeout_seconds * 1000)]
        capture_directory = None
        if args.jfr:
            original_settings = args.java_home / "lib/jfr/profile.jfc"
            settings = ET.parse(original_settings)
            disabled = ["jdk.InitialEnvironmentVariable", "jdk.InitialSystemProperty", "jdk.JVMInformation", "jdk.SystemProcess"]
            for event_name in disabled:
                event = settings.find("./event[@name='" + event_name + "']")
                if event is None:
                    event = ET.SubElement(settings.getroot(), "event", {"name": event_name})
                enabled = event.find("./setting[@name='enabled']")
                if enabled is None:
                    enabled = ET.SubElement(event, "setting", {"name": "enabled"})
                enabled.text = "false"
            selected_settings = output / "capture-profile.jfc"
            settings.write(selected_settings, encoding="utf-8", xml_declaration=True)
            record["jfr_profile"] = {"source": identity(original_settings), "selected": identity(selected_settings),
                                     "disabled_events": disabled, "scope": "single standalone capture JVM"}
            flags.append("-XX:StartFlightRecording=settings=capture-profile.jfc,dumponexit=true")
            capture_directory = output
        # The Windows native launcher expands @files before JVM file.encoding applies.
        argument_encoding = locale.getencoding() if os.name == "nt" else "utf-8"
        arguments.write_text("\n".join([*map(quote, flags), "-classpath", quote(classpath), "SourceReceiptCapture",
                             quote(project), quote(output / "capture.json"), *map(quote, args.exclude)]), encoding=argument_encoding)
        record.update(status="capturing", capture_arguments=identity(arguments))
        record["launcher_argument_encoding"] = argument_encoding
        record["requested_budget"] = {"profile": args.profile, "max_files": args.max_files,
                                      "max_bytes": args.max_bytes, "max_file_bytes": args.max_file_bytes,
                                      "capture_timeout_ms": args.capture_timeout_seconds * 1000}
        write(output / "result.json", record)
        with (output / "stdout.raw").open("wb") as stdout, (output / "stderr.raw").open("wb") as stderr:
            run([str(java / "java.exe"), *JAVA_LIMITS, "@" + str(arguments)], output / "capture-resources.json",
                stdout=stdout, stderr=stderr, check=True, timeout=args.capture_timeout_seconds + 60, cwd=capture_directory)
        if args.jfr:
            recordings = list(output.glob("hotspot-pid-*.jfr"))
            if len(recordings) != 1 or recordings[0].stat().st_size == 0:
                raise RuntimeError("One nonempty JFR recording from the owned capture process is required")
            record["flight_recording"] = identity(recordings[0])
        capture = json.loads((output / "capture.json").read_text(encoding="utf-8"))
        if capture.get("status") != "passed":
            raise RuntimeError("Source-capture pilot failed")
        if capture["full"].get("budget") != record["requested_budget"]:
            raise RuntimeError("Effective source budget differs from the requested pilot policy")
        if (capture["metrics"]["read_bytes"] != capture["full"]["bytes"]
                or capture["metrics"]["files_opened"] != capture["full"]["files"]
                or capture["metrics"]["content_buffer_bytes"] != 65536):
            raise RuntimeError("Capture counters do not confirm one content pass with the declared buffer")
        if args.expected_scope:
            expected = json.loads(args.expected_scope.read_text(encoding="utf-8"))
            if any(capture["full"][key] != expected[key] for key in ("files", "bytes")):
                raise RuntimeError("Source scope differs from the measured preparation")
            record["expected_scope"] = identity(args.expected_scope.resolve(strict=True))
        if record["helper"] != identity(helper) or record["driver"] != identity(Path(__file__)):
            raise RuntimeError("Pilot helpers changed during execution")
        if record["compiled_helper"] != identity(classes / "SourceReceiptCapture.class"):
            raise RuntimeError("Compiled pilot helper changed during execution")
        if any(artifact != identity(Path(artifact["path"])) for artifact in record["artifacts"]):
            raise RuntimeError("Product artifacts changed during execution")
        record.update(status="passed", capture_result=identity(output / "capture.json"),
                      full=capture["full"], protected=capture["protected"], metrics=capture["metrics"])
    except (Exception, KeyboardInterrupt) as failure:
        record.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        write(output / "result.json", record)
        print(json.dumps({key: record[key] for key in ("status", "version", "error") if key in record}, ensure_ascii=False))


if __name__ == "__main__":
    main()

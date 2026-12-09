"""Export a verified vendor CF into a fresh private XML source using the owned ibcmd runtime."""

import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

from validation_process import run as run_process, wait_for_memory


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def write(path, value):
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    temporary.replace(path)


def prepare(evidence_file, executable, output):
    evidence_bytes = evidence_file.read_bytes()
    evidence = json.loads(evidence_bytes)
    if evidence.get("status") != "distribution_identity_verified":
        raise ValueError("A verified vendor distribution receipt is required")
    source_entry = evidence["files"]["1cv8.cf"]
    source = Path(source_entry["path"]).resolve(strict=True)
    executable = executable.resolve(strict=True)
    if output.exists():
        raise ValueError("A fresh private output directory is required")
    output.mkdir(parents=True)
    record = {"status": "verifying_input", "started_utc": datetime.now(timezone.utc).isoformat(),
              "source_evidence": str(evidence_file), "source_evidence_sha256": hashlib.sha256(evidence_bytes).hexdigest(),
              "source_cf": str(source), "source_cf_sha256": source_entry["sha256"],
              "ibcmd": str(executable), "ibcmd_sha256": digest(executable),
              "preparer_sha256": digest(Path(__file__)), "shared_database_used": False,
              "model_requests": 0, "steps": []}
    receipt = output / "result.json"
    write(receipt, record)
    try:
        if source.stat().st_size != source_entry["size_bytes"] or digest(source) != source_entry["sha256"]:
            raise ValueError("Vendor CF differs from its verified receipt")
        write(output / "source-evidence.json", evidence)
        reserve = wait_for_memory(6 * 1024**3)
        write(output / "memory-reserve.json", reserve)
        common = ["--data=" + str(output / "data"), "--db-path=" + str(output / "empty-base")]
        steps = [
            ("create-empty-base", [str(executable), "infobase", "create", *common, "--create-database"]),
            ("export-vendor-source", [str(executable), "config", "export", *common,
                                       "--file=" + str(source), "--threads=1", str(output / "xml")]),
        ]
        for name, command in steps:
            step = {"name": name, "command": command, "status": "starting"}
            record["steps"].append(step)
            record["status"] = name
            write(receipt, record)
            with (output / (name + "-stdout.log")).open("wb") as stdout, \
                    (output / (name + "-stderr.log")).open("wb") as stderr:
                completed = run_process(command, output / (name + "-resources.json"), cwd=output,
                                        stdout=stdout, stderr=stderr, timeout=2400)
            step.update(status="completed", exit_code=completed.returncode)
            write(receipt, record)
            if completed.returncode != 0:
                raise RuntimeError(name + " returned exit code " + str(completed.returncode))
        record["status"] = "verifying_export"
        write(receipt, record)
        properties = ET.parse(output / "xml/Configuration.xml").find(".//{*}Configuration/{*}Properties")
        if properties is None:
            raise ValueError("Exported configuration properties are missing")
        version = properties.findtext("{*}Version")
        if version != evidence["version"]:
            raise ValueError("Exported configuration version differs from the vendor receipt")
        record["configuration"] = {"name": properties.findtext("{*}Name"), "version": version}
        record["source_cf_sha256_after"] = digest(source)
        if record["source_cf_sha256_after"] != source_entry["sha256"]:
            raise ValueError("Vendor CF changed during the export")
        files = 0
        size = 0
        for path in (output / "xml").rglob("*"):
            if path.is_file():
                files += 1
                size += path.stat().st_size
        record.update(status="passed", xml_files=files, xml_bytes=size, edt_import_completed=False,
                      xml_directory=str(output / "xml"))
    except Exception as error:
        record.update(status="failed", error_type=type(error).__name__, error=str(error))
        raise
    finally:
        record["finished_utc"] = datetime.now(timezone.utc).isoformat()
        write(receipt, record)
    return record


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--evidence", type=Path, required=True)
    parser.add_argument("--ibcmd", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    arguments = parser.parse_args()
    result = prepare(arguments.evidence.resolve(strict=True), arguments.ibcmd, arguments.output.resolve())
    print(json.dumps({"status": result["status"], "xml_files": result["xml_files"],
                      "receipt": str(arguments.output / "result.json")}), flush=True)

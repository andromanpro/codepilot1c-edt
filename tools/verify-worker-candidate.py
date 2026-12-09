"""Run the existing sequential artifact checks and publish one exact-package receipt."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time

from artifact_inputs import (build_input_paths, extra_bundle_paths, product_sources,
                             require_toolchain_homes, test_input_paths, validate_input_hashes)


ROOT = Path(__file__).resolve().parent.parent

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def write(path, value):
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    os.replace(temporary, path)


def validate_product_receipt(metadata, path):
    receipt = json.loads(path.read_text(encoding="utf-8"))
    artifacts = {name: sha(Path(name)) for name in metadata["artifacts"]}
    if (receipt.get("status") != "passed" or receipt.get("product_boundary_passed") is not True
            or receipt.get("test_selection", "full") != "full"
            or receipt.get("tests_failed") != 0 or receipt.get("tests_passed", 0) < 1
            or receipt.get("artifact_hashes") != artifacts or not receipt.get("test_source_hashes")):
        raise ValueError("An unchanged successful product receipt for these artifacts is required")
    if not metadata.get("build_input_hashes"):
        raise ValueError("Product build inventory is required before receipt reuse")
    sources = product_sources(ROOT)
    validate_input_hashes(metadata["build_input_hashes"],
                          build_input_paths(ROOT, sources, extra_bundle_paths(metadata)), "Product build")
    validate_input_hashes(receipt["test_source_hashes"], test_input_paths(ROOT), "Product verification")


def run(build, java, edt, output, product_report=None):
    root = ROOT
    build = build.resolve(strict=True)
    output.mkdir(parents=True, exist_ok=False)
    metadata = json.loads((build / "build.json").read_text(encoding="utf-8"))
    record = {"status": "running", "build": str(build), "version": metadata["version"], "steps": []}
    write(output / "candidate-run.json", record)

    def dependency(prefix):
        return next(name for name in metadata["classpath"]
                    if Path(name).name.startswith(prefix) and Path(name).is_file())

    def step(name, script, arguments):
        log = output / (name + ".log")
        entry = {"name": name, "status": "running", "log": str(log)}
        record["steps"].append(entry)
        write(output / "candidate-run.json", record)
        began = time.perf_counter()
        with log.open("w", encoding="utf-8") as stream:
            result = subprocess.run([sys.executable, "-O", str(root / "tools" / script), *arguments],
                                    cwd=root, stdout=stream, stderr=subprocess.STDOUT,
                                    env={**os.environ, "PYTHONUTF8": "1"},
                                    creationflags=subprocess.CREATE_NO_WINDOW | subprocess.BELOW_NORMAL_PRIORITY_CLASS)
        entry.update(status="passed" if result.returncode == 0 else "failed", exit_code=result.returncode,
                     wall_ms=(time.perf_counter() - began) * 1000, log_sha256=sha(log))
        write(output / "candidate-run.json", record)
        print(json.dumps(entry), flush=True)
        if result.returncode:
            raise RuntimeError("Candidate step failed. Full output is in " + str(log))
        return log

    try:
        require_toolchain_homes(metadata, edt, java)
        if product_report is None:
            log = step("product", "test-agent-bridge.py", ["--build", str(build), "--java-home", str(java)])
            lines = log.read_text(encoding="utf-8").splitlines()
            summary = json.loads(next(line for line in reversed(lines) if line.startswith('{"tests_passed"')))
            product_report = Path(summary["report"])
        validate_product_receipt(metadata, product_report)
        record["product_report"] = str(product_report)
        record["product_report_sha256"] = sha(product_report)
        runtime = output / "runtime"
        step("runtime", "test-worker-runtime-artifact.py", ["--build", str(build), "--java-home", str(java),
             "--junit", dependency("org.junit_"), "--hamcrest", dependency("org.hamcrest_"),
             "--gson", dependency("com.google.gson_"), "--output", str(runtime)])
        step("package", "package-agent-bridge.py", ["--build", str(build), "--java-home", str(java),
             "--edt-home", str(edt)])
        validate_product_receipt(metadata, product_report)
        step("verify", "verify-worker-package.py", ["--build", str(build), "--product-report", str(product_report),
             "--runtime-report", str(runtime / "result.json"), "--output", str(output / "result.json")])
        record["status"] = "passed"
        record["package_receipt_sha256"] = sha(output / "result.json")
    except Exception as failure:
        record.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        write(output / "candidate-run.json", record)
    return record


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, required=True)
    parser.add_argument("--java-home", type=Path, required=True)
    parser.add_argument("--edt-home", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--product-report", type=Path)
    args = parser.parse_args()
    outcome = run(args.build, args.java_home.resolve(strict=True), args.edt_home.resolve(strict=True),
                  args.output.resolve(), args.product_report.resolve(strict=True) if args.product_report else None)
    print(json.dumps({"status": outcome["status"], "version": outcome["version"],
                      "receipt": str(args.output.resolve() / "result.json")}), flush=True)

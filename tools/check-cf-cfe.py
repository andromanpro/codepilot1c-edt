"""Check a CF/CFE pair by applying it to a new disposable file infobase."""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import time


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify(ibcmd, cf, cfe, extension, prefix, purpose, output):
    inputs = {"configuration": cf, "extension": cfe}
    checksums = {name: sha(path) for name, path in inputs.items()}
    output.mkdir(parents=True, exist_ok=False)
    base = output / "base"
    export = output / "extension-export"
    native = output / "native-data"
    receipt = {"status": "running", "infobase": str(base), "extension": extension, "steps": [],
               "inputs": {name: {"path": str(path), "sha256": checksums[name]} for name, path in inputs.items()}}

    def save():
        pending = output / "result.tmp"
        pending.write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        pending.replace(output / "result.json")

    def run(label, *args):
        log = output / (label + ".log")
        entry = {"name": label, "log": str(log), "status": "running"}
        receipt["steps"].append(entry)
        save()
        started = time.monotonic()
        try:
            flags = subprocess.CREATE_NO_WINDOW if hasattr(subprocess, "CREATE_NO_WINDOW") else 0
            with log.open("wb") as stream:
                result = subprocess.run([ibcmd, "infobase", *args, f"--db-path={base}", f"--data={native}"],
                                        cwd=output, stdout=stream, stderr=subprocess.STDOUT, timeout=300,
                                        creationflags=flags)
            entry["exit_code"] = result.returncode
            if result.returncode:
                raise RuntimeError(f"{label} failed, see {log}")
            entry["status"] = "passed"
        except Exception:
            entry["status"] = "failed"
            raise
        finally:
            entry["seconds"] = round(time.monotonic() - started, 3)
            save()

    try:
        for name, path in inputs.items():
            if sha(path) != checksums[name]:
                raise RuntimeError(f"The input changed before verification: {path}")
        run("create", "create", "--create-database")
        run("load-main", "config", "load", cf)
        run("apply-main", "config", "apply", "--force")
        run("register-extension", "config", "extension", "create", f"--name={extension}",
            f"--name-prefix={prefix}", f"--purpose={purpose}")
        scope = f"--extension={extension}"
        run("load-extension", "config", "load", scope, cfe)
        run("check-extension", "config", "check", scope)
        run("apply-extension", "config", "apply", scope, "--force")
        run("export-extension", "config", "export", scope, export)
        if not (base / "1Cv8.1CD").is_file() or not (export / "Configuration.xml").is_file():
            raise RuntimeError("The platform did not preserve the checked database and its extension export")
        if checksums != {name: sha(path) for name, path in inputs.items()}:
            raise RuntimeError("An input changed during verification")
        receipt.update(status="passed", extension_export=str(export))
    except Exception as error:
        receipt.update(status="failed", error=str(error))
        raise
    finally:
        save()
    return output / "result.json"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ibcmd", type=Path, required=True)
    parser.add_argument("--cf", type=Path, required=True)
    parser.add_argument("--cfe", type=Path, required=True)
    parser.add_argument("--extension", required=True, help="Platform name of the extension in the CFE")
    parser.add_argument("--prefix", required=True, help="Name prefix of the extension in the CFE")
    parser.add_argument("--purpose", choices=["add-on", "customization", "patch"], default="add-on")
    parser.add_argument("--output", type=Path, required=True, help="New directory for the file infobase and evidence")
    args = parser.parse_args()
    cf = args.cf.resolve(strict=True)
    cfe = args.cfe.resolve(strict=True)
    if cf.suffix.lower() != ".cf" or cfe.suffix.lower() != ".cfe":
        parser.error("Expected one .cf and one .cfe file")
    print(verify(args.ibcmd.resolve(strict=True), cf, cfe, args.extension, args.prefix, args.purpose, args.output.resolve()))

"""Prepare the pinned Terminal/CDT target using the existing verified downloader."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import urlsplit


def artifacts(manifest):
    if manifest.get("schema_version") != 1 or not manifest.get("artifacts"):
        raise ValueError("A versioned nonempty target manifest is required")
    seen = set()
    result = []
    for entry in manifest["artifacts"]:
        name, version, checksum, url = [entry[key] for key in ["id", "version", "sha256", "url"]]
        if (not re.fullmatch(r"[A-Za-z0-9_.-]+", name) or name in seen
                or not re.fullmatch(r"[A-Za-z0-9_.-]+", version)
                or not re.fullmatch(r"[a-f0-9]{64}", checksum)):
            raise ValueError("Invalid or duplicate target artifact")
        filename = name + "_" + version + ".jar"
        parsed = urlsplit(url)
        if (parsed.scheme != "https" or parsed.netloc != "download.eclipse.org"
                or not parsed.path.endswith("/plugins/" + filename) or parsed.query or parsed.fragment):
            raise ValueError("The exact official Eclipse artifact URL is required")
        seen.add(name)
        result.append((entry, filename))
    return result


def prepare(manifest_file, output, downloader):
    raw = manifest_file.read_bytes()
    selected = artifacts(json.loads(raw))
    downloader = downloader.resolve(strict=True)
    output.mkdir(parents=True, exist_ok=False)
    plugins = output / "plugins"
    plugins.mkdir()
    receipt = {"status": "preparing", "manifest_sha256": hashlib.sha256(raw).hexdigest(), "artifacts": []}

    def save():
        temporary = output / "result.json.tmp"
        temporary.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
        os.replace(temporary, output / "result.json")

    save()
    try:
        for entry, filename in selected:
            destination = plugins / filename
            completed = subprocess.run([sys.executable, str(downloader), "--url", entry["url"],
                                        "--sha256", entry["sha256"], "--output", str(destination)],
                                       capture_output=True, timeout=3600,
                                       creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)
                                       | getattr(subprocess, "BELOW_NORMAL_PRIORITY_CLASS", 0))
            (output / (filename + ".download.log")).write_bytes(completed.stdout + completed.stderr)
            if completed.returncode or not destination.is_file():
                raise RuntimeError("Verified downloader failed for " + filename)
            if hashlib.sha256(destination.read_bytes()).hexdigest() != entry["sha256"]:
                raise RuntimeError("Target artifact hash mismatch for " + filename)
            receipt["artifacts"].append({**entry, "path": str(destination)})
            save()
        receipt["status"] = "passed"
    except Exception as failure:
        receipt.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        save()
    return receipt


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, default=Path(__file__).parents[1] / "agent-bridge/terminal-target-windows-x86_64.json")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--downloader", type=Path, required=True)
    args = parser.parse_args()
    result = prepare(args.manifest.resolve(strict=True), args.output.resolve(), args.downloader)
    print(json.dumps({"status": result["status"], "artifacts": len(result["artifacts"])}))

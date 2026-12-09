"""Compare bounded JVM profiles on fresh, isolated native EDT connection fixtures."""

import argparse
import hashlib
import importlib.util
import json
import os
import re
from pathlib import Path
import shutil
import statistics
import subprocess
import sys
import time


spec = importlib.util.spec_from_file_location("native_acceptance", Path(__file__).with_name("run-worker-yaxunit-acceptance.py"))
driver = importlib.util.module_from_spec(spec)
spec.loader.exec_module(driver)
write = driver.harness.write

DEFAULT_PROFILES = ("A", "B", "C", "D")
PROFILES = {"A": {"heap_mb": 2048, "processors": 2, "initial_heap_mb": 80},
            "B": {"heap_mb": 4096, "processors": 4, "initial_heap_mb": 80},
            "C": {"heap_mb": 2048, "processors": 4, "initial_heap_mb": 80},
            "D": {"heap_mb": 4096, "processors": 2, "initial_heap_mb": 80},
            "E": {"heap_mb": 8192, "processors": 2, "initial_heap_mb": 80},
            "F": {"heap_mb": 12288, "processors": 2, "initial_heap_mb": 80},
            "G": {"heap_mb": 8192, "processors": 2, "initial_heap_mb": 4096},
            "H": {"heap_mb": 12288, "processors": 2, "initial_heap_mb": 12288}}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def host_snapshot():
    script = """
    [ordered]@{
      captured_at=(Get-Date).ToString('o');
      cpu=(Get-CimInstance Win32_PerfFormattedData_PerfOS_Processor -Filter "Name='_Total'" | Select-Object PercentProcessorTime);
      memory=(Get-CimInstance Win32_PerfFormattedData_PerfOS_Memory | Select-Object AvailableMBytes,PercentCommittedBytesInUse);
      disk=(Get-CimInstance Win32_PerfFormattedData_PerfDisk_PhysicalDisk -Filter "Name='_Total'" | Select-Object CurrentDiskQueueLength,DiskBytesPersec)
    } | ConvertTo-Json -Depth 4 -Compress
    """
    result = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
                            check=True, capture_output=True, text=True, timeout=20,
                            creationflags=subprocess.CREATE_NO_WINDOW)
    return json.loads(result.stdout)


def wait_for_host(limits, output):
    observations = []
    deadline = time.monotonic() + 120
    while True:
        sample = host_snapshot()
        observations.append(sample)
        write(output, observations)
        if (sample["memory"]["AvailableMBytes"] >= limits["heap_mb"] + 4096
                and sample["cpu"]["PercentProcessorTime"] <= 60
                and sample["disk"]["CurrentDiskQueueLength"] <= 2):
            return sample
        if time.monotonic() >= deadline:
            raise RuntimeError("Workstation remains busy or lacks the selected heap plus 4 GiB reserve")
        time.sleep(5)


def gc_summary(path):
    lines = path.read_text(encoding="utf-8").splitlines()
    pauses = []
    full = 0
    collector = None
    for line in lines:
        if re.search(r"\[gc\s*\] Using ", line):
            collector = line.split("] Using ", 1)[1]
        match = re.search(r"\[gc\s*\].*GC\(\d+\) Pause .* ([0-9.]+)ms$", line)
        if match:
            pauses.append(float(match.group(1)))
            full += "Pause Full" in line
    if collector is None:
        raise ValueError("GC log does not identify the collector")
    return {"collector": collector, "pause_count": len(pauses), "full_gc_count": full,
            "pause_total_ms": sum(pauses), "longest_pause_ms": max(pauses, default=0),
            "sha256": sha(path), "path": str(path)}


def summarize(rows, profiles=None):
    profiles = {name: PROFILES[name] for name in DEFAULT_PROFILES} if profiles is None else profiles
    summaries = []
    for name, limits in profiles.items():
        selected = [row for row in rows if row["profile"] == name]
        if len(selected) != 2 or any(row["status"] != "passed" for row in selected):
            raise ValueError("Two successful runs per profile are required")
        summaries.append({"profile": name, **limits,
                          "median_wall_ms": statistics.median(row["wall_ms"] for row in selected),
                          "wall_ms": [row["wall_ms"] for row in selected],
                          "median_startup_to_tools_ms": statistics.median(row["startup_to_tools_ms"] for row in selected),
                          "peak_working_set_bytes": max(row["peak_working_set_bytes"] for row in selected),
                          "minimum_available_at_end_bytes": min(row["available_at_end_bytes"] for row in selected)})
    fastest = min(row["median_wall_ms"] for row in summaries)
    close = [row for row in summaries if row["median_wall_ms"] <= fastest * 1.10]
    preferred = min(close, key=lambda row: (row["peak_working_set_bytes"], row["processors"], row["heap_mb"]))
    return {"profiles": summaries, "preferred_profile": preferred["profile"],
            "selection_rule": "Within 10 percent of fastest median wall time, prefer smaller observed peak memory, then fewer processors and smaller heap",
            "limit": "Two observations per profile on one workstation. Fresh workspaces with existing OS caches. No development-speed or foreground-responsiveness conclusion."}


def run(profile_file, gate_file, output, selected_profiles=None, capture_gc=False):
    selected_profiles = list(DEFAULT_PROFILES) if selected_profiles is None else selected_profiles
    if (len(selected_profiles) < 2 or len(set(selected_profiles)) != len(selected_profiles)
            or any(name not in PROFILES for name in selected_profiles)):
        raise ValueError("At least two distinct known profiles are required")
    profiles = {name: PROFILES[name] for name in selected_profiles}
    output.mkdir(parents=True, exist_ok=False)
    if shutil.disk_usage(output).free < 8 * 1024**3:
        raise RuntimeError("At least 8 GiB of free disk space is required for the isolated series")
    profile = json.loads(profile_file.read_text(encoding="utf-8"))
    gate = json.loads(gate_file.read_text(encoding="utf-8"))
    if gate.get("status") != "passed" or sha(Path(gate["archive"])) != gate["archive_sha256"]:
        raise ValueError("Verified, unchanged package gate required")
    stand = Path(profile["plan"]).parent
    installed = [stand / "product-plugins" / Path(item["path"]).name for item in gate["bundles"]]
    if any(sha(path) != item["sha256"] for path, item in zip(installed, gate["bundles"])):
        raise ValueError("The owned stand does not contain the exact verified package")
    scripts = [Path(__file__).resolve(), Path(driver.__file__), Path(driver.harness.__file__),
               Path(__file__).with_name("validation_process.py"), profile_file, gate_file,
               Path(profile["plan"]), stand / "configuration/org.eclipse.equinox.simpleconfigurator/bundles.info",
               *installed]
    scripts.extend(Path(profile[key]) for key in ["http_helper", "mock_provider", "lifecycle_helper"])
    scripts.append(stand / "home/test-bases/yax/base/1Cv8.1CD")
    metadata = stand / "workspace/.metadata/.plugins"
    scripts.append(metadata / "org.eclipse.core.runtime/.settings/com._1c.g5.v8.dt.platform.services.core.prefs")
    for name in ["CpUpgradeForms", "WorkerAcceptanceTests"]:
        scripts.append(metadata / "org.eclipse.debug.core/.launches" / ("WorkerAcceptance-" + name + ".launch"))
    for name in [profile["project_name"], "CpUpgradeForms", "WorkerAcceptanceTests"]:
        for path in (stand / "projects" / name).rglob("*"):
            if path.is_symlink():
                raise ValueError("Synthetic benchmark sources cannot contain symbolic links")
            if path.is_file():
                scripts.append(path)
    hashes = {str(path): sha(path) for path in scripts}
    frozen = output / "inputs"
    frozen.mkdir()
    frozen_inputs = []
    for index, (name, digest) in enumerate(hashes.items()):
        destination = frozen / (f"{index:03d}-" + Path(name).name)
        shutil.copyfile(name, destination)
        if sha(destination) != digest:
            raise ValueError("A benchmark input changed while freezing")
        frozen_inputs.append({"source": name, "snapshot": str(destination), "sha256": digest})
    order = list(profiles) + list(reversed(profiles))
    manifest = {"version": gate["version"], "profiles": profiles, "order": order, "input_hashes": hashes,
                "frozen_inputs": frozen_inputs,
                "capture_gc": capture_gc,
                "scope": "Normal MCP synthetic worker flow and native Designer connection, without interactive1C clients",
                "host_start_requirements": {"cpu_percent_max": 60, "disk_queue_max": 2,
                                            "available_memory_mb_min": "selected heap plus 4096"},
                "inherited_java_options": {key: hashlib.sha256(os.environ[key].encode()).hexdigest()
                                           for key in ["JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"]
                                           if key in os.environ}}
    write(output / "manifest.json", manifest)
    result = {"status": "running", "runs": [], "manifest": str(output / "manifest.json")}
    write(output / "result.json", result)
    try:
        for index, name in enumerate(order, 1):
            limits = profiles[name]
            run_id = f"{index:02d}-{name}"
            baseline = wait_for_host(limits, output / (run_id + "-host-before.json"))
            candidate_profile = {**profile, "resource_limits": limits}
            if capture_gc:
                candidate_profile["capture_gc"] = True
            candidate_file = output / (run_id + "-profile.json")
            write(candidate_file, candidate_profile)
            row = {"id": run_id, "profile": name, **limits, "status": "running", "host_before": baseline}
            result["runs"].append(row)
            write(output / "result.json", result)
            print(json.dumps({"started": run_id, "limits": limits}), flush=True)
            began = time.perf_counter_ns()
            fixture = output / run_id
            outcome = driver.run(candidate_file, fixture, connection_only=True)
            row["wall_ms"] = (time.perf_counter_ns() - began) / 1_000_000
            row["status"] = outcome["status"]
            cleanup = json.loads((fixture / "service-cleanup.json").read_text(encoding="utf-8"))
            if outcome["status"] != "passed" or not cleanup["all_owned_processes_stopped"]:
                raise RuntimeError("Resource-profile fixture did not pass or left an owned process")
            resources = outcome["resources_before_shutdown"]
            row.update(startup_to_tools_ms=outcome["startup_to_tools_ms"],
                       peak_working_set_bytes=resources["peak_working_set_bytes"],
                       available_at_end_bytes=resources["available_physical_bytes"],
                       native_model_wait_ms=outcome["native_yaxunit"]["native_model_wait_ms"],
                       native_stage_elapsed_ms=outcome["native_yaxunit"]["native_stage_elapsed_ms"],
                       fixture_result=str(fixture / "result.json"))
            trace = json.loads((fixture / "mcp-trace.json").read_text(encoding="utf-8"))
            row["connect_infobase_ms"] = next(call["duration_ms"] for call in trace
                                               if call.get("tool_name") == "connect_infobase")
            if capture_gc:
                row["gc"] = gc_summary(fixture / "gc.log")
            row["host_after"] = host_snapshot()
            write(output / (run_id + "-host-after.json"), row["host_after"])
            if any(sha(Path(path)) != digest for path, digest in hashes.items()):
                raise RuntimeError("Benchmark input changed during the series")
            write(output / "result.json", result)
            print(json.dumps({"completed": run_id, "wall_ms": row["wall_ms"],
                              "startup_ms": row["startup_to_tools_ms"],
                              "peak_mib": round(row["peak_working_set_bytes"] / 1024**2, 1)}), flush=True)
        result.update(status="passed", summary=summarize(result["runs"], profiles))
    except BaseException as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        write(output / "result.json", result)
    return result


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", type=Path, required=True)
    parser.add_argument("--gate", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--profiles", nargs="+", choices=list(PROFILES), default=list(DEFAULT_PROFILES))
    parser.add_argument("--capture-gc", action="store_true")
    args = parser.parse_args()
    outcome = run(args.profile.resolve(), args.gate.resolve(), args.output.resolve(), args.profiles, args.capture_gc)
    print(json.dumps(outcome["summary"], indent=2), flush=True)

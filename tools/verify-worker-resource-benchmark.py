"""Verify frozen benchmark inputs, per-run receipts and the reported profile selection."""

import argparse
import hashlib
import json
from pathlib import Path
import statistics


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def require(condition, message):
    if not condition:
        raise ValueError(message)


def verify_frozen_inputs(root, manifest):
    entries = manifest.get("frozen_inputs", [])
    hashes = manifest["input_hashes"]
    require(len(entries) == len(hashes), "Frozen input set is incomplete")
    require({entry["source"] for entry in entries} == set(hashes), "Frozen source identities differ")
    for entry in entries:
        path = Path(entry["snapshot"]).resolve(strict=True)
        require(path.is_relative_to(root / "inputs"), "Frozen input escaped its archive")
        require(hashlib.sha256(path.read_bytes()).hexdigest() == entry["sha256"] == hashes[entry["source"]],
                "Frozen input content changed")
    return len(entries)


def verify(root):
    root = root.resolve(strict=True)
    manifest = read(root / "manifest.json")
    result = read(root / "result.json")
    count = verify_frozen_inputs(root, manifest)
    require(result["status"] == "passed", "Benchmark is incomplete")
    require(len(result["runs"]) == len(manifest["order"]), "Run count differs from the declared order")
    bases = set()
    platform_clients = set()
    summaries = []
    for row, profile in zip(result["runs"], manifest["order"]):
        require(row["profile"] == profile and row["status"] == "passed", "Run identity or status differs")
        limits = manifest["profiles"][profile]
        require(all(row[key] == value for key, value in limits.items()), "Run limits differ")
        fixture = root / row["id"]
        outcome = read(fixture / "result.json")
        native = read(fixture / "native-yaxunit.json")
        cleanup = read(fixture / "service-cleanup.json")
        require(outcome["status"] == native["status"] == "passed", "Native fixture failed")
        require(outcome["input_preserved"] and outcome["shared_source_preserved"], "Source was not preserved")
        require(outcome["negative_auth_passed"], "Bearer authorization check failed")
        require(outcome["workspace_shutdown_clean"] and outcome["edt_stop"]["exit_code"] == 0,
                "EDT did not close cleanly")
        require(outcome["provider_stop"]["running"] is False
                and not outcome["provider_stop"].get("requires_attention", False), "Provider cleanup incomplete")
        require(cleanup["all_owned_processes_stopped"] and not cleanup["remaining_processes"], "Owned process remains")
        require(native["verification_scope"] == "native_connection_cleanup" and not native["cases"]
                and native["agents_after_binding"] and not native["clients_after_binding"], "Fixture scope differs")
        command = read(fixture / "effective-plan.json")["command"]
        require(command.count("-eclipse.keyring") == 1, "Explicit private keyring is required")
        keyring = Path(command[command.index("-eclipse.keyring") + 1]).resolve()
        require(keyring == (fixture / "security/secure_storage").resolve(), "Keyring escaped the private fixture")
        require(outcome["private_keyring_created"] == keyring.is_file(), "Private keyring receipt differs")
        require([argument for argument in command if argument.startswith("-Xmx")] == [f"-Xmx{limits['heap_mb']}m"],
                "Effective heap differs")
        require([argument for argument in command if argument.startswith("-XX:ActiveProcessorCount=")]
                == [f"-XX:ActiveProcessorCount={limits['processors']}"], "Effective processor count differs")
        if "initial_heap_mb" in limits:
            require([argument for argument in command if argument.startswith("-Xms")]
                    == [f"-Xms{limits['initial_heap_mb']}m"], "Effective initial heap differs")
        resources = outcome["resources_before_shutdown"]
        if manifest.get("capture_gc", False):
            gc = row["gc"]
            require(Path(gc["path"]).resolve() == (fixture / "gc.log").resolve(), "GC log escaped fixture")
            require(hashlib.sha256((fixture / "gc.log").read_bytes()).hexdigest() == gc["sha256"], "GC log changed")
        require(row["startup_to_tools_ms"] == outcome["startup_to_tools_ms"]
                and row["peak_working_set_bytes"] == resources["peak_working_set_bytes"]
                and row["available_at_end_bytes"] == resources["available_physical_bytes"], "Reported measurement differs")
        bases.add(read(fixture / "native-fixture.json")["copied_base_sha256"])
        for agent in native["agents_after_binding"]:
            require(bool(agent.get("ExecutablePath")), "Native platform identity unavailable")
            platform_clients.add(agent["ExecutablePath"])
        baseline = row["host_before"]
        require(baseline["memory"]["AvailableMBytes"] >= limits["heap_mb"] + 4096
                and baseline["cpu"]["PercentProcessorTime"] <= 60
                and baseline["disk"]["CurrentDiskQueueLength"] <= 2, "Host start guard was violated")
    require(len(bases) == 1 and len(platform_clients) == 1, "Base or platform differed between runs")
    for profile, limits in manifest["profiles"].items():
        rows = [row for row in result["runs"] if row["profile"] == profile]
        require(len(rows) == 2, "Two repeats are required")
        summaries.append({"profile": profile, **limits,
                          "median_wall_ms": statistics.median(row["wall_ms"] for row in rows),
                          "wall_ms": [row["wall_ms"] for row in rows],
                          "median_startup_to_tools_ms": statistics.median(row["startup_to_tools_ms"] for row in rows),
                          "peak_working_set_bytes": max(row["peak_working_set_bytes"] for row in rows),
                          "minimum_available_at_end_bytes": min(row["available_at_end_bytes"] for row in rows)})
    require(summaries == result["summary"]["profiles"], "Summary differs from raw measurements")
    fastest = min(row["median_wall_ms"] for row in summaries)
    preferred = min((row for row in summaries if row["median_wall_ms"] <= fastest * 1.10),
                    key=lambda row: (row["peak_working_set_bytes"], row["processors"], row["heap_mb"]))
    require(preferred["profile"] == result["summary"]["preferred_profile"], "Profile selection differs")
    return {"status": "passed", "frozen_inputs": count, "native_runs": len(result["runs"]),
            "preferred_profile": preferred["profile"], "profiles": summaries,
            "platform_executable": next(iter(platform_clients)), "base_sha256": next(iter(bases)),
            "manifest_sha256": hashlib.sha256((root / "manifest.json").read_bytes()).hexdigest(),
            "result_sha256": hashlib.sha256((root / "result.json").read_bytes()).hexdigest()}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--benchmark", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    outcome = verify(args.benchmark)
    args.output.write_text(json.dumps(outcome, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: outcome[key] for key in ["status", "frozen_inputs", "native_runs", "preferred_profile"]}))

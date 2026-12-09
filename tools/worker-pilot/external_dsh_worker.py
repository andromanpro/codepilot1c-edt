#!/usr/bin/env python
"""Host-owned facade controller for one subscription DSH worker attempt."""
from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import threading
import time
import uuid
from urllib.parse import urlsplit


BOOTSTRAP_FIELDS = {"schema_version", "protocol_version", "endpoint", "capability", "job_id", "lease_id", "attempt",
                    "specification_sha256", "catalog_sha256", "deadline_epoch_ms", "max_steps", "timeout_ms", "controller"}
CONTROLLER_FIELDS = {"kind", "provider_id", "model", "reasoning_effort", "network_route", "billing", "node_executable",
                     "dsh_executable", "dsh_home", "hermes_home", "project", "controller_script", "controller_sha256",
                     "binding_script", "binding_sha256", "headless_script", "headless_sha256", "sdk_manifest",
                     "sdk_manifest_sha256", "profile_manifest_sha256", "working_directory", "output_directory"}
SDK_EXPORTS = {
    "schema": "default as z", "brand": "brandString", "agent": "installModelSelection",
    "llm": "createUserMessage, BlockAssembler, AssistantStreamAccumulator, expandAssistantStream, joinAssistantStreamText",
    "session": "SessionSeq", "session_query": "SessionQueryError", "util": "assertNever",
    "mcp_bridge": "createMcpToolDefinition", "mcp": "Client, StreamableHTTPClientTransport",
    "projection": "n as projectJsonRun, t as boundJsonLine",
}
SUPPORTED_SDK_VERSIONS = {"0.2.0-rc.2", "0.2.2-rc.1"}
DISABLED_ROWS = ["headless-startup", "headless-runner", "session-title-llm", "agent-instructions", "skill", "skill-filesystem", "tool-skill",
                 "compaction-basic", "command-compact", "image-offload", "tool-result-pruner", "spill-policy",
                 "repeat-tool-reminder", "goal-round-driver", "subagent", "subagent-spawn-in-process",
                 "subagent-fork-in-process", "tool-subagent", "tool-subagent-fork", "tool-subagent-control",
                 "tool-subagent-list-agents", "tool-workflow", "workflow-ptc", "tool-ralph", "tool-web", "tool-bash",
                 "tool-pwsh", "tool-jobs", "tool-fs", "tool-fs-search", "tool-goal", "tool-todo", "tool-plugin-manager"]


class ControllerFailure(Exception):
    def __init__(self, code):
        self.code = code if isinstance(code, str) and re.fullmatch(r"[A-Z][A-Z0-9_]{0,119}", code) else "DSH_CONTROLLER_FAILED"
        super().__init__(self.code)


def require(condition, code):
    if not condition:
        raise ControllerFailure(code)


def digest(path):
    path = Path(path)
    before = path.stat(follow_symlinks=False)
    require(path.is_file() and not path.is_symlink() and 0 < before.st_size <= 16 * 1024 * 1024, "INVALID_CONTROLLER_ASSET")
    value = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(65536), b""):
            value.update(chunk)
    after = path.stat(follow_symlinks=False)
    require((before.st_ino, before.st_size, before.st_mtime_ns) == (after.st_ino, after.st_size, after.st_mtime_ns), "CONTROLLER_ASSET_CHANGED")
    return value.hexdigest()


def checked_json(path, maximum=65536):
    path = Path(path)
    require(path.is_absolute() and path.is_file() and not path.is_symlink() and path.stat().st_size <= maximum, "INVALID_PRIVATE_INPUT")
    before = path.stat(follow_symlinks=False)
    with path.open("rb") as stream:
        data = stream.read(maximum + 1)
    require(len(data) <= maximum, "PRIVATE_INPUT_TOO_LARGE")
    after = path.stat(follow_symlinks=False)
    require((before.st_ino, before.st_size, before.st_mtime_ns) == (after.st_ino, after.st_size, after.st_mtime_ns), "PRIVATE_INPUT_CHANGED")
    try:
        return json.loads(data.decode("utf-8"))
    except (ValueError, UnicodeError):
        raise ControllerFailure("INVALID_PRIVATE_INPUT") from None


def bootstrap(path, controller_path):
    value = checked_json(path)
    require(isinstance(value, dict) and set(value) == BOOTSTRAP_FIELDS and type(value["schema_version"]) is int
            and type(value["protocol_version"]) is int and value["schema_version"] == value["protocol_version"] == 1, "INVALID_BOOTSTRAP")
    for key in ["job_id", "lease_id"]:
        try:
            require(str(uuid.UUID(value[key])) == value[key], "INVALID_BOOTSTRAP_IDENTITY")
        except (ValueError, TypeError, AttributeError):
            raise ControllerFailure("INVALID_BOOTSTRAP_IDENTITY") from None
    for key in ["capability", "specification_sha256", "catalog_sha256"]:
        require(isinstance(value[key], str) and re.fullmatch(r"[a-f0-9]{64}", value[key]), "INVALID_BOOTSTRAP_DIGEST")
    require(type(value["attempt"]) is int and value["attempt"] >= 1 and type(value["max_steps"]) is int
            and 1 <= value["max_steps"] <= 100 and type(value["timeout_ms"]) is int and 100 <= value["timeout_ms"] <= 3600000
            and type(value["deadline_epoch_ms"]) is int and value["deadline_epoch_ms"] > time.time_ns() // 1000000, "INVALID_BOOTSTRAP_BOUNDS")
    url = urlsplit(value["endpoint"])
    require(url.scheme == "http" and url.hostname in {"localhost", "127.0.0.1", "::1"} and url.port and url.username is None
            and url.password is None and not url.query and not url.fragment
            and url.path == f'/worker/{value["job_id"]}/{value["lease_id"]}/mcp', "INVALID_WORKER_ENDPOINT")
    profile = value["controller"]
    require(isinstance(profile, dict) and set(profile) == CONTROLLER_FIELDS and profile["kind"] == "dsh"
            and profile["model"] == "glm-5.3-flash" and profile["network_route"] == "direct" and profile["billing"] == "subscription"
            and profile["reasoning_effort"] in {"low", "medium", "high", "max"}, "INVALID_DSH_PROFILE")
    require(all(value["capability"].lower() not in str(item).lower() for item in profile.values()), "PRIVATE_VALUE_IN_PROFILE")
    for name in ["controller", "binding", "headless"]:
        asset = Path(profile[name + "_script"])
        require(asset.is_absolute() and digest(asset) == profile[name + "_sha256"], "CONTROLLER_ASSET_CHANGED")
    require(Path(profile["controller_script"]).resolve() == Path(controller_path).resolve(), "CONTROLLER_IDENTITY_MISMATCH")
    manifest_path = Path(profile["sdk_manifest"])
    require(manifest_path.is_absolute() and digest(manifest_path) == profile["sdk_manifest_sha256"], "SDK_MANIFEST_CHANGED")
    working, output = Path(profile["working_directory"]), Path(profile["output_directory"])
    require(working.is_absolute() and output.is_absolute() and working.is_dir() and output.is_dir()
            and working.resolve() == Path(path).resolve().parent and output.resolve().is_relative_to(working.resolve())
            and output.resolve() != working.resolve(), "INVALID_OUTPUT_DIRECTORY")
    for key in ["node_executable", "dsh_executable", "dsh_home", "hermes_home"]:
        item = Path(profile[key])
        require(item.is_absolute() and item.exists(), "INVALID_DSH_RUNTIME_PATH")
    return value


def materialize(manifest, directory, binding_source, headless_source):
    """Resolve only declared public SDK entry files, with no profile or credential access."""
    require(manifest.get("schema_version") == 1 and manifest.get("dsh_version") in SUPPORTED_SDK_VERSIONS
            and set(SDK_EXPORTS).issubset(manifest.get("modules", {})), "INVALID_SDK_MANIFEST")
    lines = []
    for name, entry in manifest["modules"].items():
        path = Path(entry["path"])
        require(path.is_absolute() and digest(path) == entry["sha256"], "SDK_SOURCE_CHANGED")
        if name in SDK_EXPORTS:
            lines.append(f'export {{ {SDK_EXPORTS[name]} }} from {json.dumps(path.as_uri())};')
    executor = manifest["modules"].get("native_executor")
    if manifest["dsh_version"] == "0.2.2-rc.1":
        require(executor is not None, "SDK_NATIVE_EXECUTOR_MISSING")
        lines.append(f'export {{ NativeToolExecutor }} from {json.dumps(Path(executor["path"]).as_uri())};')
    else:
        lines.append("export const NativeToolExecutor = undefined;")
    directory = Path(directory)
    directory.mkdir(parents=True, exist_ok=False)
    imports = directory / "sdk-imports.mjs"
    imports.write_text("\n".join(lines) + "\n", encoding="utf-8")
    for source in [binding_source, headless_source]:
        destination = directory / Path(source).name
        destination.write_bytes(Path(source).read_bytes())
    return {"sdk_imports_sha256": digest(imports), "runtime_directory": str(directory)}


def job_overlay(config, bootstrap_path, headless_path, base_model_overlay=None, *, sdk_version="0.2.0-rc.2"):
    require(config.get("provider") == "zai-coding-plan" and config.get("model") == "glm-5.3-flash", "SUBSCRIPTION_ROUTE_CHANGED")
    overlay = list(base_model_overlay if base_model_overlay is not None else [{"id": "agent-default-model", "config": dict(config)}])
    overlay.extend({"id": name, "disabled": True} for name in DISABLED_ROWS)
    tools = [{"id": "tools", "config": {"mode": "native", "maxParallelSubCalls": 1}}]
    if sdk_version == "0.2.2-rc.1":
        tools = [{"id": "tools", "config": {}}, {"id": "tool-executor-native", "disabled": False},
                 {"id": "tool-executor-ptc", "disabled": True},
                 {"id": "credentials", "disabled": False, "config": {"watch": False}}]
    overlay.extend([
        {"id": "agent-loop", "config": {"agents": [], "maxParallelToolCalls": 1}},
        *tools,
        {"insert": [{"id": "codepilot-job-runner", "name": Path(headless_path).as_uri(), "inject": [],
         "config": {"jobBootstrap": str(bootstrap_path), "json": True}}]},
    ])
    return overlay


def load_module(name, path, expected):
    require(digest(path) == expected, "TRUSTED_WRAPPER_CHANGED")
    spec = importlib.util.spec_from_file_location(name, path)
    require(spec is not None and spec.loader is not None, "TRUSTED_WRAPPER_UNAVAILABLE")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def atomic_json(path, value):
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    os.replace(temporary, path)


class ParentInputRelay:
    """Discard parent data, preserving EOF as the sole control signal for the child."""
    def __init__(self, source, destination):
        # An open parent pipe can outlive this daemon. Avoid BufferedReader's shutdown lock.
        if source is getattr(sys.stdin, "buffer", None):
            source = getattr(source, "raw", source)
        self.destination = destination
        self.lock = threading.Lock()
        self.closed = False
        self.thread = threading.Thread(target=self._read, args=(source,), daemon=True, name="dsh-parent-eof")

    def start(self):
        self.thread.start()

    def _read(self, source):
        try:
            while source.read(1):
                pass
        except (OSError, ValueError):
            pass
        finally:
            self.close()

    def close(self):
        with self.lock:
            if not self.closed:
                self.closed = True
                self.destination.close()


def run(path, *, wrapper=None, helper=None, popen=subprocess.Popen, parent_input=None):
    value = bootstrap(Path(path), Path(__file__))
    profile = value["controller"]
    manifest = checked_json(Path(profile["sdk_manifest"]), 256 * 1024)
    if wrapper is None:
        item = manifest["common_wrapper"]
        wrapper = load_module("trusted_dsh_run", item["path"], item["sha256"])
    os.environ["HERMES_HOME"] = profile["hermes_home"]
    if helper is None:
        item = manifest["hermes_helper"]
        require(digest(item["path"]) == item["sha256"], "HERMES_HELPER_CHANGED")
        helper = wrapper.load_helper()
    cwd = helper.prepare(profile["project"])
    require(Path(helper.executable()).resolve() == Path(profile["dsh_executable"]).resolve(), "DSH_EXECUTABLE_CHANGED")
    child_env = wrapper.network_environment(helper.child_env(), "direct")
    child_env["DSH_HOME"] = profile["dsh_home"]
    child_env["HERMES_HOME"] = profile["hermes_home"]
    config = wrapper.apply_overrides(wrapper.model_config(profile["dsh_executable"], child_env), "glm-5.3-flash", None)
    require(config.get("reasoningEffort") == profile["reasoning_effort"], "DSH_EFFORT_CHANGED")
    output = Path(profile["output_directory"])
    materialized = materialize(manifest, output / "runtime", profile["binding_script"], profile["headless_script"])
    overlay = job_overlay(config, Path(path), output / "runtime" / Path(profile["headless_script"]).name,
                          wrapper.run_patch(config, None), sdk_version=manifest["dsh_version"])
    overlay_path = output / "job.patch.json"
    overlay_path.write_text(json.dumps(overlay, ensure_ascii=False), encoding="utf-8")
    cli = manifest["cli"]
    require(digest(cli["path"]) == cli["sha256"], "DSH_CLI_CHANGED")
    command = [profile["node_executable"], "--max-old-space-size=512", "--v8-pool-size=2", cli["path"],
               "--profile", "headless", "--patch", str(overlay_path)]
    record = {"schema_version": 1, "status": "prepared", "model": "glm-5.3-flash", "provider": "zai-coding-plan",
              "reasoning_effort": config["reasoningEffort"], "network_route": "direct", "billing": "subscription",
              "profile_manifest_sha256": profile["profile_manifest_sha256"], **materialized}
    job_id = f'codepilot-dsh-{value["job_id"]}-{value["lease_id"]}'
    lock, lock_record = helper.acquire_lock()
    process = None
    relay = None
    try:
        lock_record["job"] = job_id
        atomic_json(lock, lock_record)
        atomic_json(output / "receipt.json", record)
        with (output / "events.ndjson").open("wb") as events, (output / "stderr.log").open("wb") as errors:
            process = popen(command, cwd=cwd, env=child_env, stdin=subprocess.PIPE, stdout=events, stderr=errors,
                            shell=False, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            relay = ParentInputRelay(parent_input if parent_input is not None else sys.stdin.buffer, process.stdin)
            relay.start()
            record.update(status="running", pid=process.pid)
            atomic_json(output / "receipt.json", record)
            remaining = min(value["timeout_ms"] / 1000, value["deadline_epoch_ms"] / 1000 - time.time())
            try:
                process.wait(timeout=max(0.001, remaining))
            except subprocess.TimeoutExpired:
                relay.close()
                record["status"] = "cancelling"
                atomic_json(output / "receipt.json", record)
                process.wait(timeout=45)
        result = checked_json(output / "controller-result.json")
        record.update(status="settled", exit_code=process.returncode, finalize_acknowledged=result.get("finalize_acknowledged") is True)
        atomic_json(output / "receipt.json", record)
        return 0 if process.returncode == 0 and record["finalize_acknowledged"] and not result.get("cleanup_failure") else 1
    finally:
        if relay is not None:
            relay.close()
        # The host owns escalation. Keep this lock owner alive until its child settles or the host stops the owned tree.
        if process is not None and process.poll() is None:
            process.wait()
        helper.release_lock(lock, job_id)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bootstrap", required=True, type=Path)
    arguments = parser.parse_args()
    try:
        return run(arguments.bootstrap)
    except Exception:
        print('{"status":"failed","code":"DSH_CONTROLLER_FAILED"}')
        return 1


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    raise SystemExit(main())

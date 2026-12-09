"""Inspect a recorded private EDT or explicitly cancel its pending p2 trust dialog."""

import argparse
import ctypes
from ctypes import wintypes
from datetime import datetime, timezone
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import uuid
import zipfile

import psutil

from validation_process import JAVAC_LIMITS, JAVA_LIMITS, owned_stand_root, validation_slot


def inspect(session_file, project, java_home, *, cancel_p2_trust=False, worker_specification=None,
            inspect_infobase_access=False, cancel_infobase_access=False,
            native_signatures=False, refresh_native_signatures=False, force_signature_file=None, source_reuse=None):
    session_file = session_file.resolve(strict=True)
    session = json.loads(session_file.read_text(encoding="utf-8"))
    stand = Path(session["output"]).resolve(strict=True)
    workspace = Path(session["workspace"]).resolve(strict=True)
    if (not stand.is_relative_to(owned_stand_root()) or session_file != stand / "result.json"
            or workspace != stand / "workspace" or session.get("status") != "running"):
        raise ValueError("A running private EDT session is required")
    if sum((cancel_p2_trust, worker_specification is not None,
            inspect_infobase_access, cancel_infobase_access,
            native_signatures, refresh_native_signatures, force_signature_file is not None, source_reuse is not None)) > 1:
        raise ValueError("Choose one native probe action")
    if worker_specification is not None:
        worker_specification = worker_specification.resolve(strict=True)
        if not worker_specification.is_relative_to(stand) or worker_specification.is_relative_to(stand / "projects"):
            raise ValueError("Worker specification must belong to private evidence")
    process = psutil.Process(session["pid"])
    command = process.cmdline()
    if "-data" not in command or Path(command[command.index("-data") + 1]).resolve() != workspace:
        raise ValueError("The process belongs to another workspace")
    born = process.create_time()
    source = Path(__file__).with_name("OwnedEdtReadinessProbe.java")
    compiler = java_home.resolve(strict=True) / "bin/javac.exe"
    runtime = java_home / "bin/java.exe"
    digest = hashlib.sha256(b"versioned-agent-class-v1" + source.read_bytes() + compiler.read_bytes()).hexdigest()
    probe_class = "OwnedEdtReadinessProbe_" + digest[:12]
    cache = Path(__file__).resolve().parents[1] / ".runs/owned-readiness-probe" / digest
    jar = cache / "probe.jar"
    with validation_slot():
        if not jar.is_file():
            classes = cache / "classes"
            classes.mkdir(parents=True, exist_ok=True)
            generated_source = cache / (probe_class + ".java")
            generated_source.write_text(source.read_text(encoding="utf-8").replace(
                "OwnedEdtReadinessProbe", probe_class), encoding="utf-8")
            subprocess.run([str(compiler), *JAVAC_LIMITS, "--release", "17", "-encoding", "UTF-8",
                            "-d", str(classes), str(generated_source)], check=True, capture_output=True)
            manifest = "Manifest-Version: 1.0\r\nAgent-Class: " + probe_class + "\r\nMain-Class: " + probe_class + "\r\n\r\n"
            with zipfile.ZipFile(jar, "w", zipfile.ZIP_DEFLATED) as archive:
                archive.writestr("META-INF/MANIFEST.MF", manifest)
                for item in classes.rglob("*.class"):
                    archive.write(item, item.relative_to(classes).as_posix())
    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + "-" + uuid.uuid4().hex[:8]
    output = stand / "diagnostics" / stamp
    output.mkdir(parents=True, exist_ok=False)
    report = output / "readiness.json"
    with (output / "attach.log").open("w", encoding="utf-8") as stream:
        action = ["cancel-p2-trust"] if cancel_p2_trust else []
        if inspect_infobase_access or cancel_infobase_access:
            action = ["cancel-infobase-access" if cancel_infobase_access else "inspect-infobase-access"]
        if worker_specification is not None:
            action = ["worker-tools:" + str(worker_specification)]
        if native_signatures or refresh_native_signatures:
            action = ["refresh-native-signatures" if refresh_native_signatures else "native-signatures"]
        if force_signature_file is not None:
            action = ["force-native-signatures:" + force_signature_file]
        if source_reuse is not None:
            if source_reuse not in {"enabled", "disabled"}:
                raise ValueError("Source reuse must be enabled or disabled")
            action = ["source-reuse:" + source_reuse]
        operation = subprocess.run([str(runtime), *JAVA_LIMITS, "--add-modules", "jdk.attach", "-jar", str(jar),
                        str(process.pid), str(jar), str(workspace), project, str(report), *action],
                        check=False, stdout=stream, stderr=subprocess.STDOUT,
                        timeout=45)
    if operation.returncode:
        raise RuntimeError("Owned readiness inspection failed, see " + str(output / "attach.log"))
    deadline = time.monotonic() + 1800
    deferred = worker_specification is not None or native_signatures or refresh_native_signatures or force_signature_file is not None
    while deferred and not report.is_file():
        if not process.is_running() or process.create_time() != born:
            raise ValueError("The EDT process changed during inspection")
        if time.monotonic() >= deadline:
            raise TimeoutError("Owned native inspection report did not settle")
        time.sleep(0.25)
    if not process.is_running() or process.create_time() != born:
        raise ValueError("The EDT process changed during inspection")
    value = json.loads(report.read_text(encoding="utf-8"))
    if (value.get("pid") != process.pid or Path(value["workspace"]).resolve() != workspace
            or value.get("project") != project or value.get("probe_class") != probe_class):
        raise ValueError("Readiness report identity differs")
    if cancel_p2_trust and (value.get("action") != "cancel-p2-trust" or value.get("cancelled") is not True):
        raise ValueError("Native p2 cancellation was not confirmed")
    if inspect_infobase_access and (value.get("action") != "inspect-infobase-access" or value.get("dialog_count") != 1):
        raise ValueError("Native infobase dialog inspection was not confirmed")
    if cancel_infobase_access and (value.get("action") != "cancel-infobase-access" or value.get("cancelled") is not True):
        raise ValueError("Native infobase dialog cancellation was not confirmed")
    if worker_specification is not None and (value.get("action") != "worker-tools" or value.get("model_calls") != 0):
        raise ValueError("Native worker tool inspection was not confirmed")
    if (native_signatures or refresh_native_signatures or force_signature_file is not None) and value.get("action") != "native-signatures":
        raise ValueError("Native signature inspection was not confirmed")
    if value.get("failure_type") and (native_signatures or refresh_native_signatures or force_signature_file is not None):
        raise ValueError("Native signature inspection failed: " + value["failure_type"])
    if source_reuse is not None and (value.get("action") != "source-reuse"
            or value.get("enabled") != (source_reuse == "enabled") or value.get("cache_cleared") is not True):
        raise ValueError("Source reuse setting was not confirmed")
    (output / "receipt.json").write_text(json.dumps({"status": "passed", "pid": process.pid,
        "process_created_at": born, "source_sha256": hashlib.sha256(source.read_bytes()).hexdigest(),
        "jar_sha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
        "report_sha256": hashlib.sha256(report.read_bytes()).hexdigest()}, indent=2) + "\n", encoding="utf-8")
    return report, value


def verify_signature_fixture(session_file, project, java_home, relative_path, output):
    session = json.loads(session_file.read_text(encoding="utf-8"))
    stand = Path(session["output"]).resolve(strict=True)
    root = (stand / "projects" / project).resolve(strict=True)
    relative = Path(relative_path)
    if relative.is_absolute() or ".." in relative.parts or relative.suffix != ".bsl":
        raise ValueError("A project-relative synthetic BSL module is required")
    target = (root / relative).resolve(strict=True)
    if not target.is_relative_to(root) or not output.resolve().is_relative_to(stand / "diagnostics"):
        raise ValueError("Signature experiment must use the recorded private project and diagnostics")
    output.mkdir(parents=True, exist_ok=False)
    original = target.read_bytes()
    original_stat = target.stat()
    (output / "original.bsl").write_bytes(original)
    result = {"status": "running", "project": project, "path": relative.as_posix(),
        "original_sha256": hashlib.sha256(original).hexdigest(), "phases": []}

    def observe(label, refresh, settle=False, force=False):
        report, value = inspect(session_file, project, java_home,
            native_signatures=not refresh and not force, refresh_native_signatures=refresh and not force,
            force_signature_file=relative.as_posix() if force else None)
        disk_hash = hashlib.sha256(target.read_bytes()).hexdigest()
        entry = value["signatures"].get(relative.as_posix())
        result["phases"].append({"name": label, "report": str(report),
            "disk_sha256": disk_hash, "native_sha256": entry.get("signature") if entry else None,
            "match": bool(entry) and entry["signature"] == disk_hash,
            "elapsed_ms": value["elapsed_ms"], "last_resource_update": value["last_resource_update"]})
        phase = result["phases"][-1]
        if settle and not phase["match"]:
            deadline = time.monotonic() + 30
            while not phase["match"] and time.monotonic() < deadline:
                time.sleep(0.25)
                phase = observe(label + "_settling", refresh, force=force)
        return phase

    try:
        first = observe("original", True)
        if not first["match"]:
            raise ValueError("Original synthetic module signature does not match its bytes")
        marker = b"\n// NativeSignatureProbe A\n"
        target.write_bytes(original + marker)
        prepared = observe("fixture_prepared", True, settle=True)
        if not prepared["match"]:
            raise ValueError("Prepared synthetic module signature does not match its bytes")
        before = target.stat()
        target.write_bytes(original + marker.replace(b" A\n", b" B\n"))
        os.utime(target, ns=(before.st_atime_ns, before.st_mtime_ns))
        result["same_size_mtime_preserved"] = target.stat().st_size == before.st_size and target.stat().st_mtime_ns == before.st_mtime_ns
        observe("external_preserved_timestamp", False)
        observe("external_preserved_timestamp_after_refresh", True)
        forced = observe("external_preserved_timestamp_forced", False, settle=True, force=True)
        if not forced["match"]:
            raise ValueError("Forced native import did not capture changed bytes")
        result["status"] = "completed"
    except BaseException as error:
        result.update(status="failed", error_type=type(error).__name__, error=str(error))
        raise
    finally:
        target.write_bytes(original)
        os.utime(target, ns=(original_stat.st_atime_ns, original_stat.st_mtime_ns))
        restored = observe("restored", True, settle=True)
        result["restored_exact_bytes"] = target.read_bytes() == original
        result["restored_native_matches"] = restored["match"]
        (output / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return result


def ntfs_basic_info(path, original=None):
    """Read or restore FILE_BASIC_INFO for the owned external-write regression."""
    api = ctypes.WinDLL("kernel32", use_last_error=True)
    api.CreateFileW.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD,
                               wintypes.LPVOID, wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE]
    api.CreateFileW.restype = wintypes.HANDLE
    api.CloseHandle.argtypes = [wintypes.HANDLE]
    api.GetFileInformationByHandleEx.argtypes = [wintypes.HANDLE, ctypes.c_int, wintypes.LPVOID, wintypes.DWORD]
    api.SetFileInformationByHandle.argtypes = api.GetFileInformationByHandleEx.argtypes
    data = ctypes.create_string_buffer(40) if original is None else ctypes.create_string_buffer(original, 40)
    access = 0x80000000 if original is None else 0x100
    handle = api.CreateFileW(str(path), access, 7, None, 3, 0x00200000, None)
    if handle == wintypes.HANDLE(-1).value:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        operation = api.GetFileInformationByHandleEx if original is None else api.SetFileInformationByHandle
        if not operation(handle, 0, data, 40):
            raise ctypes.WinError(ctypes.get_last_error())
        return data.raw
    finally:
        api.CloseHandle(handle)


def verify_checkpoint_fixture(session_file, project, java_home, relative_path, output, *, source_format="source-stream-sha256-v1",
                              ready_timeout_s=30):
    import source_identity
    manifest_format = source_format == source_identity.FORMAT
    if source_format not in {"source-stream-sha256-v1", source_identity.FORMAT}:
        raise ValueError("Unknown source format")
    if not 1 <= ready_timeout_s <= 3600:
        raise ValueError("A bounded native readiness timeout is required")
    session = json.loads(session_file.read_text(encoding="utf-8"))
    stand = Path(session["output"]).resolve(strict=True)
    root = (stand / "projects" / project).resolve(strict=True)
    target = (root / relative_path).resolve(strict=True)
    if not stand.is_relative_to(owned_stand_root()) or not target.is_relative_to(root) \
            or target.suffix != ".bsl" or not output.resolve().is_relative_to(stand / "diagnostics"):
        raise ValueError("A recorded private synthetic module and diagnostics directory are required")
    output.mkdir(parents=True, exist_ok=False)
    module = importlib.util.spec_from_file_location("checkpoint_fixture_client",
        Path(__file__).with_name("run-worker-main-configuration-acceptance.py"))
    main = importlib.util.module_from_spec(module)
    module.loader.exec_module(main)
    client = main.Client(session, output)
    client.request("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
        "clientInfo": {"name": "native-source-checkpoint-fixture", "version": "1"}})
    client.helper._post(session["mcp_endpoint"], {"jsonrpc": "2.0", "method": "notifications/initialized"},
        client.authorization, 30, client.mcp_session)
    original = target.read_bytes()
    original_stat = target.stat()
    (output / "original.bsl").write_bytes(original)
    extra = root / "src/NativeCheckpointProbe.txt"
    if extra.exists():
        raise ValueError("The synthetic membership probe path is already occupied")
    result = {"status": "running", "project": project, "model_calls": 0, "source_format": source_format, "phases": []}
    mutated = False

    def disk_hash():
        paths = []
        for name in ["src", "DT-INF", ".settings", ".project"]:
            path = root / name
            paths.extend([path] if path.is_file() else (q for q in path.rglob("*") if q.is_file()))
        digest = hashlib.sha256()
        leaves = {}
        for path in sorted(paths, key=lambda q: str(q.relative_to(root)).encode("utf-16-be")):
            name = path.relative_to(root).as_posix()
            data = path.read_bytes()
            leaves[name] = (len(data), hashlib.sha256(data).hexdigest())
            digest.update(name.encode("utf-8") + b"\0")
            digest.update(data)
            digest.update(b"\0")
        return source_identity.identity(leaves) if manifest_format else digest.hexdigest()

    def observe(label):
        deadline = time.monotonic() + 30
        phase = {"name": label, "attempts": []}
        result["phases"].append(phase)
        while True:
            state = client.call("edt_infobase_state", {"project": project, "delivery_identity": True,
                "source_receipt": True, "source_observation_strategy": "native_bracketed_single_content_capture",
                "source_format": source_format})
            phase["attempts"].append({"source_receipt": state["source_receipt"],
                "source_snapshot_stable": state.get("source_snapshot_stable"),
                "metrics": state["source_capture_metrics"]})
            phase["total_read_bytes"] = sum(metrics.get("read_bytes", 0)
                for attempt in phase["attempts"] for metrics in attempt["metrics"])
            if state["source_receipt"].get("complete") and state.get("source_snapshot_stable"):
                break
            if time.monotonic() >= deadline:
                raise ValueError("Synthetic source checkpoint did not settle")
            time.sleep(0.25)
        expected = disk_hash()
        actual = state["source_receipt"].get("source_identity" if manifest_format else "sha256")
        if actual != expected:
            raise ValueError("Checkpoint source hash differs from independent current content")
        phase.update(sha256=expected["sha256"] if manifest_format else expected,
                     identity=actual, metrics=state["source_capture_metrics"][0])
        (output / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        return phase

    try:
        readiness_began = time.monotonic()
        deadline = readiness_began + ready_timeout_s
        attempts = 0
        while True:
            state = client.native_readiness(project)
            attempts += 1
            result["native_preparation"] = {"wall_ms": (time.monotonic() - readiness_began) * 1000,
                "attempts": attempts, "last_observation": state, "scope": "preparation before source qualification"}
            (output / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            if state.get("snapshot_stable") is True and state.get("generation_available") is True:
                break
            if time.monotonic() >= deadline:
                raise TimeoutError("Native project initialization did not settle before source qualification")
            time.sleep(min(5, max(0, deadline - time.monotonic())))
        baseline = observe("baseline")
        warm = observe("warm")
        if warm["metrics"].get("strategy") != ("manifest_incremental" if manifest_format else "verified_v1_reuse"):
            raise ValueError("Synthetic checkpoint did not establish verified reuse")
        before = target.stat()
        changed = original.replace(b" ", b"\t", 1)
        if changed == original:
            raise ValueError("A synthetic module with whitespace is required")
        mutated = True
        target.write_bytes(changed)
        os.utime(target, ns=(before.st_atime_ns, before.st_mtime_ns))
        rewritten = observe("same_size_mtime_external_write")
        if rewritten["sha256"] == baseline["sha256"] or rewritten["total_read_bytes"] == 0:
            raise ValueError("Persistent external write reused a stale content identity")
        if manifest_format and rewritten["total_read_bytes"] < len(changed):
            raise ValueError("The incremental checkpoint must read the externally changed leaf")
        target.write_bytes(original)
        os.utime(target, ns=(original_stat.st_atime_ns, original_stat.st_mtime_ns))
        observe("module_restored")
        basic = ntfs_basic_info(target)
        target.write_bytes(changed)
        ntfs_basic_info(target, basic)
        restored_times = observe("restored_ntfs_times_external_write")
        if restored_times["sha256"] == baseline["sha256"] or restored_times["total_read_bytes"] < len(changed):
            raise ValueError("Restored NTFS times reused a stale source identity")
        target.write_bytes(original)
        os.utime(target, ns=(original_stat.st_atime_ns, original_stat.st_mtime_ns))
        observe("ntfs_times_module_restored")
        extra.write_bytes(b"owned membership probe\n")
        added = observe("unregistered_source_added")
        if added["total_read_bytes"] < len(b"owned membership probe\n"):
            raise ValueError("The new source must be read before its leaf can be reused")
        extra.unlink()
        observe("unregistered_source_removed")
        with target.open("r+b", buffering=0):
            writer = observe("open_writer")
            if writer["metrics"].get("strategy") != ("manifest_full_fallback" if manifest_format else "full_fallback"):
                raise ValueError("An open writer bypassed the full-reader fallback")
        observe("writer_closed")
        observe("final_warm")
        result["status"] = "passed"
    except Exception as error:
        result.update(status="failed", error_type=type(error).__name__, error=str(error))
        (output / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    finally:
        try:
            if target.read_bytes() != original:
                target.write_bytes(original)
                os.utime(target, ns=(original_stat.st_atime_ns, original_stat.st_mtime_ns))
            if extra.exists() and extra.read_bytes() == b"owned membership probe\n":
                extra.unlink()
            if mutated:
                inspect(session_file, project, java_home, refresh_native_signatures=True)
            if result["phases"]:
                restored = observe("cleanup_restored")
                result["restored_source_sha256"] = restored["sha256"]
        except Exception as error:
            result.update(status="failed", cleanup_error={"type": type(error).__name__, "message": str(error)})
        result["restored_exact_bytes"] = target.read_bytes() == original
        (output / "result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return result


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--session", type=Path, required=True)
    parser.add_argument("--project", required=True)
    parser.add_argument("--java-home", type=Path, required=True)
    parser.add_argument("--cancel-p2-trust", action="store_true",
        help="Cancel exactly one p2 TrustAuthorityDialog in this recorded private process")
    parser.add_argument("--inspect-infobase-access", action="store_true",
        help="Inspect exactly one native infobase access dialog without returning credentials")
    parser.add_argument("--cancel-infobase-access", action="store_true",
        help="Cancel exactly one native infobase access dialog in the recorded private process")
    parser.add_argument("--worker-specification", type=Path,
        help="Inspect host tool preparation for one owned specification without opening a model")
    parser.add_argument("--native-signatures", action="store_true",
        help="Read cached native EDT resource signatures in the recorded private project")
    parser.add_argument("--refresh-native-signatures", action="store_true",
        help="Refresh the recorded private project before reading native signatures")
    parser.add_argument("--force-signature-file",
        help="Force native import of one private project-relative file before reading signatures")
    parser.add_argument("--source-reuse", choices=["enabled", "disabled"],
        help="Set and clear the verified source cache in this recorded private JVM")
    parser.add_argument("--signature-fixture",
        help="Exercise and restore one synthetic private BSL module, including preserved timestamp writes")
    parser.add_argument("--checkpoint-fixture",
        help="Validate public source checkpoint reuse and external-change handling on one synthetic module")
    parser.add_argument("--source-format", default="source-stream-sha256-v1",
        choices=["source-stream-sha256-v1", "source-manifest-sha256-v2"], help="Explicit checkpoint identity format")
    parser.add_argument("--ready-timeout-s", type=int, default=30, help="Separate native preparation budget before the source fixture")
    parser.add_argument("--output", type=Path,
        help="New private diagnostics directory for the signature fixture")
    args = parser.parse_args()
    if args.checkpoint_fixture:
        if args.output is None:
            parser.error("--checkpoint-fixture requires --output")
        result = verify_checkpoint_fixture(args.session, args.project, args.java_home,
            args.checkpoint_fixture, args.output, source_format=args.source_format, ready_timeout_s=args.ready_timeout_s)
        print(json.dumps({"status": result["status"], "phases": len(result["phases"]),
            "restored_exact_bytes": result["restored_exact_bytes"]}, ensure_ascii=False))
        raise SystemExit(0 if result["status"] == "passed" and result["restored_exact_bytes"] else 1)
    if args.signature_fixture:
        if args.output is None:
            parser.error("--signature-fixture requires --output")
        result = verify_signature_fixture(args.session, args.project, args.java_home,
            args.signature_fixture, args.output)
        print(json.dumps(result, ensure_ascii=False))
        raise SystemExit(0 if result["status"] == "completed" and result["restored_exact_bytes"] else 1)
    report, value = inspect(args.session, args.project, args.java_home,
        cancel_p2_trust=args.cancel_p2_trust, worker_specification=args.worker_specification,
        inspect_infobase_access=args.inspect_infobase_access, cancel_infobase_access=args.cancel_infobase_access,
        native_signatures=args.native_signatures, refresh_native_signatures=args.refresh_native_signatures,
        force_signature_file=args.force_signature_file, source_reuse=args.source_reuse)
    fields = ("action", "cancelled", "dialog_class", "return_code") if args.cancel_p2_trust else (
        "idle", "active_stage", "pipeline", "active_segments")
    if args.worker_specification is not None:
        fields = ("action", "worker_tools_ready", "model_calls", "elapsed_ms", "failure_causes")
    if args.inspect_infobase_access or args.cancel_infobase_access:
        fields = ("action", "dialog_class", "settings_present", "access", "user_present", "password_present", "cancelled")
    if args.native_signatures or args.refresh_native_signatures or args.force_signature_file is not None:
        fields = ("action", "resources", "elapsed_ms", "wait_ms", "read_ms", "synchronization_settled")
    if args.source_reuse is not None:
        fields = ("action", "enabled", "cache_cleared")
    print(json.dumps({"report": str(report), **{name: value[name] for name in fields if name in value}}, ensure_ascii=False))

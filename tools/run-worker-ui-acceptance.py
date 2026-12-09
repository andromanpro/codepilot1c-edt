"""Qualify worker-owned UI success, refusal, cancellation and recovery on a private native base."""

import argparse
import importlib.util
import json
from pathlib import Path
import sys
import time
import uuid

ROOT = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("worker_ui_shared", ROOT / "run-worker-acceptance.py")
shared = importlib.util.module_from_spec(spec)
spec.loader.exec_module(shared)
native = shared.load("worker_ui_native", ROOT / "run-worker-yaxunit-acceptance.py")
sys.path.insert(0, str(ROOT))
import source_identity


def verify(worker, request, terminal, output, profile):
    result = {"status": "running", "scope": "Native worker UI on an isolated synthetic file base",
              "paid_model_requests": 0, "cases": [], "computer_use": False}
    report = output / "native-worker-ui.json"
    project = "CpUpgradeForms"
    storage = output / "workspace/.metadata/.plugins/com.codepilot1c.core/ui-runs"
    current_job = None
    owned_environment = None

    def save():
        shared.write(report, result)

    def call(name, arguments):
        return shared.unwrap(request("tools/call", {"name": name, "arguments": arguments}))

    def settled(operation):
        deadline = time.monotonic() + 240
        while True:
            status = call("edt_operation_status", {"job_id": operation["job_id"], "timeout_ms": 1000})
            if status.get("state") in {"DONE", "FAILED"}:
                shared.require(status["state"] == "DONE", "native setup operation completed")
                return status
            if time.monotonic() >= deadline:
                raise TimeoutError("Native UI setup operation remains pending")

    def primary(previous, *, stage=None):
        deadline = time.monotonic() + 210
        while True:
            paths = set(storage.glob("ui-*.json")) - previous
            shared.require(len(paths) <= 1, "one original UI run belongs to the serialized worker")
            if paths:
                path = next(iter(paths))
                value = json.loads(path.read_text(encoding="utf-8"))
                if value.get("terminal") is True or stage is not None and value.get("stage") == stage:
                    return path, value
            if time.monotonic() >= deadline:
                raise TimeoutError("The original native UI run did not reach its required stage")
            time.sleep(0.2)

    try:
        result["binding"] = native.verify(worker, request, terminal, output, profile, connection_only=True)
        inventory = call("edt_infobase_bind", {"action": "list", "project": project})
        bases = [row for row in inventory["bases"] if project in row.get("owners", [])]
        shared.require(len(bases) == 1, "one native base is assigned to the private project")
        base_uuid = bases[0]["base_uuid"]
        result["base_uuid"] = base_uuid
        result["refresh"] = settled(call("edt_infobase_refresh", {"project": project}))
        checkpoint = call("edt_infobase_state", {"project": project, "delivery_identity": True, "source_receipt": True})
        result["checkpoint"] = checkpoint
        save()
        if checkpoint.get("configuration_synchronized") is not True and profile.get("prepare_main_delivery") is True:
            result["fixture_delivery"] = settled(call("edt_diagnostics", {"command": "update_infobase", "project_name": project,
                "full_reload": True, "async": True, "keep_connected": True}))
            checkpoint = call("edt_infobase_state", {"project": project, "delivery_identity": True, "source_receipt": True})
            result["checkpoint_after_fixture_delivery"] = checkpoint
            save()
        shared.require(checkpoint.get("configuration_synchronized") is True
                       and checkpoint.get("source_snapshot_stable") is True
                       and checkpoint["source_receipt"].get("complete") is True, "native UI starts from synchronized source and database")
        pin = {"target_binding": checkpoint["target_binding"], "generation_id": checkpoint["generation_id"],
               **source_identity.fields(checkpoint["source_receipt"])}
        path = output / "projects" / project
        initial_sources = {str(file.relative_to(path)): shared.sha(file) for file in path.rglob("*") if file.is_file()}
        window = profile.get("ui_initial_window", "")
        driver = profile.get("ui_driver", "direct")
        shared.require(driver in {"direct", "testpilot"}, "Known private UI driver required")
        environment = call("edt_test_client", {"action": "environment_status"})
        result["environment_before"] = environment
        if environment.get("ready") is not True:
            prepared = settled(call("edt_test_client", {"action": "prepare_environment"}))
            result["environment_preparation"] = prepared
            environment = call("edt_test_client", {"action": "environment_status"})
            shared.require(environment.get("ready") is True, "shared native UI environment is ready before worker cases")
            owned_environment = environment["environment_id"]
        save()

        for kind in ["positive", "expected_failure", "cancel", "recovery"]:
            arguments = {"case_name": "native-ui", "idempotency_key": kind, "steps": [
                {"action": "wait", "expected_window": window, "expect": {"window": window}, "wait_timeout_ms": 5000}]}
            if kind in {"expected_failure", "cancel"}:
                missing = "IntentionallyMissingNativeUiForm"
                wait = 30000 if kind == "cancel" else 500
                if driver == "testpilot":
                    arguments["steps"].append({"action": "wait", "expected_form": missing,
                                               "wait_timeout_ms": wait, "expect": {"form": missing}})
                else:
                    # The first step identifies the live window before the batch is dispatched.
                    arguments["steps"].append({"action": "wait", "expected_window": window,
                                               "expected_form": missing, "wait_timeout_ms": wait})
            assignment = {"schema_version": 1, "architecture": "Execute only the assigned read-only native UI assertion.",
                          "configuration": "Synthetic private CpUpgradeForms configuration.",
                          "bsp": "BSP is absent from this synthetic UI transport fixture.",
                          "rules": "Preserve sources and business data. The architect owns base selection and cleanup.",
                          "acceptance_criteria": "Retain the original UI result, source delivery and verified process cleanup.",
                          "read_files": ["src/Configuration/Configuration.mdo"], "write_files": [], "tests": [],
                          "expected_delivery": pin,
                          "ui_execution": {"target": "task", "base_uuid": base_uuid, "cases": ["native-ui"],
                                           "windows": [window], "operation_timeout_s": 40, "readiness_timeout_s": 90}}
            if driver == "testpilot":
                assignment["ui_execution"].update(driver=driver, forms=["IntentionallyMissingNativeUiForm"])
            assignment = shared.versioned_assignment(assignment, path)
            specification = {"request_id": "ui-native-" + uuid.uuid4().hex,
                             "task": "UI_NATIVE_FIXTURE|" + json.dumps(arguments, ensure_ascii=False),
                             "project_path": str(path), "profile": "code", "provider_id": "fixture", "model": "synthetic-tool-model",
                             "assignment": assignment, "allowed_tools": ["edt_ui_run", "ask_architect"],
                             "input_files": ["src/Configuration/Configuration.mdo", "worker-context.json"],
                             "max_steps": 4, "timeout_ms": 240000, "experiment_arm": "native-ui-correctness", "attempt": 1}
            previous = set(storage.glob("ui-*.json"))
            case = {"kind": kind, "specification": specification}
            result["cases"].append(case)
            current_job = worker({"action": "submit", "specification": specification})["job_id"]
            case["job_id"] = current_job
            save()
            if kind == "cancel":
                _, observed = primary(previous, stage="waiting_for_result")
                shared.require(observed.get("terminal") is not True, "native cancellation occurs during the original UI operation")
                case["cancel_reply"] = worker({"action": "cancel", "job_id": current_job})
            outcome = terminal(current_job)
            case["worker_job"] = outcome
            receipt_path, receipt = primary(previous)
            case.update(primary_path=str(receipt_path), primary_sha256=shared.sha(receipt_path), primary=receipt)
            save()
            shared.require(receipt.get("driver", "direct") == driver, "The assigned UI driver actually ran")
            shared.require(receipt.get("cleanup_verified") is True,
                           "the original native UI run completed owned cleanup")
            shared.require(not native.client_details(output), "no owned thin or thick client remains after the UI case")
            expected_pass = kind in {"positive", "recovery"}
            shared.require(receipt.get("test_passed") is expected_pass, "native UI pass/failure matches the independently assigned case")
            if expected_pass:
                shared.require(outcome["status"] == "COMPLETED", "positive worker UI assignment completed")
            if kind == "expected_failure":
                summary = receipt.get("summary", {})
                shared.require(summary.get("failed_step_index") == 1 and any(
                    step.get("step_index") == 1 and step.get("state") == "condition_timeout"
                    for step in summary.get("steps", [])), "the dispatched second wait reached its expected timeout")
            if kind == "cancel":
                shared.require(outcome["status"] == "CANCELLED" and receipt.get("cancellation_requested") is True,
                               "worker cancellation is recorded in both original job and UI run")
            if receipt.get("outcome_unknown") is True:
                preview = call("edt_ui_run", {"action": "review_preview", "ui_run_id": receipt["ui_run_id"]})
                case["review"] = call("edt_ui_run", {"action": "review", "ui_run_id": receipt["ui_run_id"],
                    "expected_receipt_sha256": preview["receipt_sha256"],
                    "verified_outcome": "This isolated case dispatched only a TestClient wait assertion for a deliberately missing form. No business mutation was submitted. The source manifest is unchanged and the owned client is closed."})
            closed = call("edt_ui_run", {"action": "status", "ui_run_id": receipt["ui_run_id"]})
            shared.require(closed.get("session_closed") is not False, "native UI task session closed after any required architect review")
            settlement_started = time.monotonic()
            while True:
                settled_worker = worker({"action": "status", "job_id": current_job})
                if settled_worker.get("host_tool_operations_pending") == 0:
                    break
                if time.monotonic() - settlement_started >= 20:
                    raise TimeoutError("Original worker host operations remain pending after UI cleanup")
                time.sleep(0.05)
            case["host_settlement_wait_ms"] = (time.monotonic() - settlement_started) * 1000
            case["audit"] = worker({"action": "audit", "job_id": current_job, "audit": {
                "verdict": "accepted" if expected_pass else "rejected", "artifact_sha256": shared.sha(receipt_path),
                "elapsed_ms": 0, "state_verified": True}})
            current_job = None
            save()
        final_sources = {str(file.relative_to(path)): shared.sha(file) for file in path.rglob("*") if file.is_file()}
        shared.require(initial_sources == final_sources, "all native UI source inputs remain unchanged")
        result.update(status="passed", source_preserved=True)
        return result
    except BaseException as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        if current_job:
            try:
                result["cleanup_cancel"] = worker({"action": "cancel", "job_id": current_job})
                result["cleanup_worker"] = terminal(current_job)
            except Exception as failure:
                result["cleanup_error"] = {"type": type(failure).__name__, "message": str(failure)}
        for saved in storage.glob("ui-*.json"):
            original = json.loads(saved.read_text(encoding="utf-8"))
            if original.get("terminal") is True and original.get("cleanup_verified") is not True:
                try:
                    preview = call("edt_ui_run", {"action": "cleanup_preview", "ui_run_id": original["ui_run_id"]})
                    recovered = settled(call("edt_ui_run", {"action": "cleanup", "ui_run_id": original["ui_run_id"],
                                                              "expected_plan_sha256": preview["plan_sha256"]}))
                    result.setdefault("cleanup_recovery", []).append(recovered)
                except Exception as failure:
                    result.setdefault("cleanup_recovery_errors", []).append({"type": type(failure).__name__, "message": str(failure)})
        if owned_environment:
            try:
                result["environment_cleanup"] = settled(call("edt_test_client", {"action": "cleanup_environment",
                                                                            "environment_id": owned_environment}))
            except Exception as failure:
                result["environment_cleanup_error"] = {"type": type(failure).__name__, "message": str(failure)}
                if result["status"] == "passed":
                    result["status"] = "cleanup_unconfirmed"
                    save()
                    raise RuntimeError("The owned native UI environment cleanup is unconfirmed") from failure
        save()


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--allow-client-window", action="store_true")
    args = parser.parse_args()
    if not args.allow_client_window:
        parser.error("An explicitly authorized own-client session is required")
    profile = json.loads(args.profile.read_text(encoding="utf-8"))
    main = shared.load("worker_ui_approved_seed", ROOT / "run-worker-main-configuration-acceptance.py")
    seed, seed_receipt = main.approved_main_seed(profile)

    def prepare(stand, output):
        shared.write(output / "approved-ui-seed.json", seed_receipt)
        return native.prepare(stand, output, main_project_source=seed)

    result = shared.run(args.profile.resolve(), args.output.resolve(), prepare=prepare, verify=verify)
    remaining = native.process_details(args.output.resolve())
    shared.write(args.output / "service-cleanup.json", {"remaining_processes": remaining, "all_owned_processes_stopped": not remaining})
    return 0 if result["status"] == "passed" and not remaining else 1


if __name__ == "__main__":
    raise SystemExit(main())

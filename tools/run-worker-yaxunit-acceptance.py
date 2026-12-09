"""Run the embedded worker's native YAxUnit route on a private synthetic infobase copy."""

import argparse
import ctypes
from functools import partial
import hashlib
import importlib.util
import json
import msvcrt
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
import uuid
import urllib.error
import urllib.request

import source_identity


spec = importlib.util.spec_from_file_location("worker_acceptance", Path(__file__).with_name("run-worker-acceptance.py"))
harness = importlib.util.module_from_spec(spec)
spec.loader.exec_module(harness)


def prepare(stand, output, *, main_project_source=None):
    projects = []
    for name in ["CpUpgradeForms", "WorkerAcceptanceTests"]:
        destination = output / "projects" / name
        source = stand / "projects" / name
        if name == "CpUpgradeForms" and main_project_source is not None:
            source = main_project_source
        shutil.copytree(source, destination)
        harness.write(destination / "worker-context.json", {"configuration": "Synthetic CpUpgradeForms native fixture",
              "platform": "8.3.27.2342", "rules": "Preserve sources and the explicit private infobase binding"})
        projects.append(destination)
    source = stand / "home/test-bases/yax/base/1Cv8.1CD"
    create = ctypes.WinDLL("kernel32", use_last_error=True).CreateFileW
    create.argtypes = [ctypes.c_wchar_p, ctypes.c_uint32, ctypes.c_uint32, ctypes.c_void_p,
                       ctypes.c_uint32, ctypes.c_uint32, ctypes.c_void_p]
    create.restype = ctypes.c_void_p
    handle = create(str(source), 0x80000000, 1, None, 3, 128, None)
    if handle == ctypes.c_void_p(-1).value:
        raise ctypes.WinError(ctypes.get_last_error())
    # FILE_SHARE_READ prevents copying a source that has an active writer.
    descriptor = msvcrt.open_osfhandle(handle, os.O_RDONLY | os.O_BINARY)
    with os.fdopen(descriptor, "rb") as stream:
        data = stream.read()
    base = output / "home/test-bases/yax/base"
    base.mkdir(parents=True)
    (base / source.name).write_bytes(data)
    metadata = output / "workspace/.metadata/.plugins"
    preferences = metadata / "org.eclipse.core.runtime/.settings"
    preferences.mkdir(parents=True)
    name = "com._1c.g5.v8.dt.platform.services.core.prefs"
    previous = stand / "workspace/.metadata/.plugins/org.eclipse.core.runtime/.settings" / name
    lines = previous.read_text(encoding="utf-8").splitlines()
    runtime_lines = [line for line in lines if "PREF_RUNTIME_INSTALLATIONS_XML_" in line]
    harness.require(len(runtime_lines) == 1 and "2342" in runtime_lines[0], "owned runtime installation profile")
    (preferences / name).write_text("eclipse.preferences.version=1\n" + runtime_lines[0] + "\n", encoding="utf-8")
    launches = metadata / "org.eclipse.debug.core/.launches"
    launches.mkdir(parents=True)
    for project in ["CpUpgradeForms", "WorkerAcceptanceTests"]:
        file = "WorkerAcceptance-" + project + ".launch"
        shutil.copy2(stand / "workspace/.metadata/.plugins/org.eclipse.debug.core/.launches" / file, launches / file)
    harness.write(output / "native-fixture.json", {"source_base": str(source), "private_base": str(base),
                                                  "copied_base_sha256": hashlib.sha256(data).hexdigest(),
                                                  "base_bytes": len(data), "projects": [str(p) for p in projects]})
    return projects


def process_details(output):
    root = str(output).replace("'", "''")
    script = ("Get-CimInstance Win32_Process -Filter \"Name='1cv8.exe' OR Name='1cv8c.exe'\" | "
              "Where-Object { $_.CommandLine -like '*" + root + "*' } | "
              "Select-Object ProcessId,ParentProcessId,CommandLine,ExecutablePath,CreationDate | ConvertTo-Json -Compress")
    result = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script],
                            capture_output=True, text=True, check=True, creationflags=subprocess.CREATE_NO_WINDOW)
    text = result.stdout.strip()
    if not text:
        return []
    value = json.loads(text)
    return value if isinstance(value, list) else [value]


def is_designer_agent(process):
    command = process.get("CommandLine", "").lower().split()
    return "designer" in command and "/agentmode" in command


def client_details(output):
    return [process for process in process_details(output) if not is_designer_agent(process)]


def agent_details(output):
    return [process for process in process_details(output) if is_designer_agent(process)]


def owned_clients(output):
    return [process["ProcessId"] for process in client_details(output)]


def wait_until(predicate, timeout, criterion):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(0.2)
    raise TimeoutError(criterion)


def verify(worker, request, terminal, output, profile, connection_only=False):
    verification_started = time.perf_counter_ns()
    project = output / "projects/WorkerAcceptanceTests"
    module = "src/CommonModules/Тесты_Оснастка/Module.bsl"
    before_source = harness.sha(project / module)
    result = {"status": "running", "client_window_authorized": not connection_only, "cases": [],
              "verification_scope": "native_connection_cleanup" if connection_only else "native_yaxunit_cases"}
    harness.write(output / "native-yaxunit.json", result)

    def call(name, arguments):
        return harness.unwrap(request("tools/call", {"name": name, "arguments": arguments}))

    def ready():
        endpoint = profile["mcp_endpoint"].removesuffix("/mcp") + "/health/ready"
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        try:
            response = opener.open(endpoint, timeout=30)
        except urllib.error.HTTPError as pending:
            response = pending
        with response:
            readiness = json.loads(response.read())
        harness.write(output / "semantic-readiness.json", readiness)
        states = {project["name"]: project["state"] for project in readiness.get("projects", [])}
        return all(states.get(name) == "ready" for name in ["CpUpgradeForms", "WorkerAcceptanceTests"])

    def reports():
        return set((output / "workspace/.codepilot/runs/yaxunit").glob("*/result.json"))

    assigned_delivery = None

    def accept_positive(case, body):
        harness.require(body.get("tests_verified") is True and body.get("tests_total") == 1,
                        "one exact positive native test verified")
        if profile.get("verify_worker_evidence", False):
            harness.require(body.get("delivery_verified") is True
                            and case["worker_result"]["result"]["verification"]["complete"] is True,
                            "worker records complete pinned primary test evidence")
            case["accepted_audit"] = worker({"action": "audit", "job_id": case["job_id"],
                                            "audit": {"verdict": "accepted", "artifact_sha256": case["native_sha256"],
                                                      "elapsed_ms": 0}})
            harness.require(case["accepted_audit"]["acceptance_status"] == "accepted",
                            "complete primary native evidence passes the actual acceptance entry point")

    def specification(test):
        prepared = {"request_id": "native-yax-" + uuid.uuid4().hex,
                "task": "RUN_YAX_FIXTURE|WorkerAcceptanceTests|" + test,
                "project_path": str(project), "profile": "qa", "provider_id": "fixture",
                "model": "synthetic-tool-model", "allowed_tools": ["run_yaxunit_tests", "ask_architect"],
                "input_files": [module], "max_steps": 4, "timeout_ms": 150000,
                "experiment_arm": "native-1c-yaxunit", "attempt": 1,
                "assignment": {"schema_version": 1, "architecture": "Run the exact assigned deployed synthetic test.",
                               "configuration": "Isolated CpUpgradeForms with WorkerAcceptanceTests extension.",
                               "bsp": "Synthetic fixture uses YAxUnit and has no BSP dependency.",
                               "rules": "Preserve all sources and the explicit private infobase binding.",
                               "acceptance_criteria": "Return the actual native test outcome for independent verification.",
                               "read_files": [module], "write_files": [], "tests": [test]}}
        if profile.get("assignment_schema", 1) == 2:
            prepared["assignment"] = harness.versioned_assignment(prepared["assignment"], project)
            prepared["input_files"].append("worker-context.json")
        if assigned_delivery is not None:
            prepared["assignment"]["expected_delivery"] = dict(assigned_delivery)
        return prepared

    current_job = None
    try:
        wait_until(ready, 180, "Native configuration model did not become ready")
        result["native_model_wait_ms"] = (time.perf_counter_ns() - verification_started) / 1_000_000
        if profile.get("verify_parent_context", False):
            parent = output / "projects/CpUpgradeForms"
            parent_path = "src/Configuration/Configuration.mdo"
            call("read_file", {"path": "CpUpgradeForms/" + parent_path})
            parent_source = (parent / parent_path).read_text(encoding="utf-8-sig")
            prepared = specification("unused")
            prepared.update(profile="explore", task="READ_PARENT_FIXTURE|CpUpgradeForms/" + parent_path,
                            allowed_tools=["read_file", "ask_architect"], experiment_arm="native-parent-context")
            assignment = prepared["assignment"]
            assignment["tests"] = []
            assignment["parent_project"] = {"project_path": str(parent), "read_files": [parent_path]}
            assignment["context_sources"].append({"id": "parent-configuration", "project": "parent",
                 "path": parent_path, "version": "synthetic-CpUpgradeForms-1", "sha256": harness.sha(parent / parent_path)})
            assignment["context_evidence"]["configuration"]["source_ids"].append("parent-configuration")
            current_job = worker({"action": "submit", "specification": prepared})["job_id"]
            accepted = terminal(current_job)
            harness.require(accepted["status"] == "COMPLETED", "native parent context read completed")
            harness.require(accepted["metrics"]["tool_calls"] == 1, "one exact parent read performed")
            harness.require(accepted["context_before"] == accepted["context_after"], "parent source identity preserved")

            def parent_read_response():
                events = [json.loads(line) for line in (output / "provider.jsonl").read_text(encoding="utf-8").splitlines()]
                return next((json.loads(message["content"]) for event in events for message in event["request"]["messages"]
                             if message.get("role") == "tool" and message.get("tool_call_id") == "fixture-parent-read"), None)

            read_response = wait_until(parent_read_response, 5, "Native parent tool response was not captured")
            harness.verify_read(read_response, parent_source)
            wrong = json.loads(json.dumps(prepared))
            wrong["request_id"] = "wrong-parent-" + uuid.uuid4().hex
            unrelated = output / "projects" / profile["project_name"]
            wrong["assignment"]["parent_project"] = {"project_path": str(unrelated), "read_files": [profile["input_file"]]}
            wrong_source = wrong["assignment"]["context_sources"][-1]
            wrong_source.update(path=profile["input_file"], sha256=harness.sha(unrelated / profile["input_file"]))
            current_job = worker({"action": "submit", "specification": wrong})["job_id"]
            denied = terminal(current_job)
            harness.require(denied["status"] == "FAILED" and denied["result"]["error_code"] == "SETUP_FAILED",
                            "unrelated project rejected by the native parent binding")
            harness.require(denied["metrics"]["model_requests"] == 0, "wrong parent rejected before model access")
            result["parent_context"] = {"status": "passed", "accepted": accepted, "wrong_parent": denied,
                                        "read_result": read_response, "source_sha256": harness.sha(parent / parent_path)}
            current_job = None
        result["binding"] = call("connect_infobase", {"project_name": "CpUpgradeForms", "kind": "file",
                                                     "database_path": str(output / "home/test-bases/yax/base"), "login": "stack-runner",
                                                     "set_primary": True, "force": False})
        result["clients_after_binding"] = client_details(output)
        result["agents_after_binding"] = agent_details(output)
        identity_arguments = {"project": "WorkerAcceptanceTests", "delivery_identity": True}
        if profile.get("verify_delivery_identity", False):
            identity_before = call("edt_infobase_state", identity_arguments)
            result["delivery_identity"] = {"before": identity_before}
            harness.write(output / "native-yaxunit.json", result)
            harness.require(identity_before["generation_available"] is True, "native extension generation is available")
        if profile.get("verify_extension_delivery", False):
            if profile.get("change_delivery_source", False):
                method_arguments = {"projectName": "WorkerAcceptanceTests",
                                    "filePath": module.removeprefix("src/"), "name": "ПроверкаСложения"}
                method = call("bsl_get_method_body", method_arguments)
                original = (project / module).read_text(encoding="utf-8-sig")
                lines = original.splitlines()
                harness.require(lines[method["startLine"] - 1:method["endLine"]] == method["text"].splitlines(),
                                "native method source and disk source match before delivery change")
                marker = "EDT delivery fixture " + uuid.uuid4().hex
                insert_at = method["endLine"] - 1
                harness.require(lines[insert_at].strip().lower().startswith(("конецпроцедуры", "конецфункции")),
                                "native method end identifies the assigned insertion point")
                lines.insert(insert_at, "    // " + marker)
                call("write_file", {"path": "WorkerAcceptanceTests/" + module,
                                    "content": "\n".join(lines) + "\n", "overwrite": True})
                changed_method = call("bsl_get_method_body", method_arguments)
                harness.require(marker in changed_method["text"], "native method read observes the delivery source change")
                changed_hash = harness.sha(project / module)
                harness.require(changed_hash != before_source, "delivery scenario uses a changed source revision")
                result["delivery_source_change"] = {"before_sha256": before_source, "delivery_sha256": changed_hash,
                                                    "marker": marker, "native_method": changed_method}
                before_source = changed_hash
                if profile.get("verify_delivery_identity", False):
                    dirty = call("edt_infobase_state", identity_arguments)
                    result["delivery_identity"]["after_source_change"] = dirty
                    harness.write(output / "native-yaxunit.json", result)
                    harness.require(dirty["generation_id"] == identity_before["generation_id"],
                                    "a source-only edit preserves the deployed extension generation")
            arguments = {"extension_project": "WorkerAcceptanceTests", "base_project": "CpUpgradeForms"}
            if profile.get("verify_delivery_identity", False):
                arguments["keep_connected"] = True
            preview = call("edt_update_extension", {**arguments, "dry_run": True})
            harness.require(preview["updated"] is False and preview["base_project"] == "CpUpgradeForms",
                            "extension preview resolves the actual parent without loading")
            rejected = request("tools/call", {"name": "edt_update_extension", "arguments": {
                **arguments, "base_project": profile["project_name"], "dry_run": True}})
            harness.require(rejected["result"].get("isError") is True, "extension delivery refuses a different parent")
            scheduled = call("edt_update_extension", {**arguments, "async": True})
            harness.require(scheduled["updated"] is False, "scheduled delivery is pending completion")
            deadline = time.monotonic() + 180
            operation = None
            while time.monotonic() < deadline:
                operation = call("update_infobase_status", {"job_id": scheduled["job_id"]})
                if operation["state"] in {"DONE", "FAILED"}:
                    break
                time.sleep(2)
            result["extension_delivery"] = {"preview": preview, "scheduled": scheduled, "operation": operation}
            harness.write(output / "native-yaxunit.json", result)
            harness.require(operation is not None and operation["state"] == "DONE", "native extension reload completed")
            delivered = json.loads(operation["result"])
            harness.require(delivered["updated"] is True and delivered["engine"] == "EDT.reloadInfobase",
                            "native extension reload reports actual completion")
            harness.require(delivered["target_binding"] == preview["target_binding"], "delivery preserves the prepared infobase binding")
            harness.require(harness.sha(project / module) == before_source, "native extension reload preserves test sources")
            result["extension_delivery"]["delivered"] = delivered
            if profile.get("verify_delivery_identity", False):
                after = call("edt_infobase_state", identity_arguments)
                result["delivery_identity"]["after_delivery"] = after
                harness.write(output / "native-yaxunit.json", result)
                harness.require(after["generation_available"] is True and after["snapshot_stable"] is True,
                                "delivered extension has a stable native generation")
                harness.require(after["configuration_synchronized"] is True,
                                "native project synchronization agrees with the delivered generation")
                harness.require(after["generation_id"] != identity_before["generation_id"],
                                "changed source produces a distinct deployed extension generation")
            if profile.get("verify_pinned_delivery", False):
                pinned_state = call("edt_infobase_state", {**identity_arguments, "source_receipt": True})
                harness.require(pinned_state["configuration_synchronized"] is True
                                and pinned_state["source_snapshot_stable"] is True
                                and pinned_state["source_receipt"]["complete"] is True,
                                "a pinned test receipt has synchronized native and source checkpoints")
                source_fields = source_identity.fields(pinned_state["source_receipt"])
                source_field, source_value = next(iter(source_fields.items()))
                expected = {"target_binding": pinned_state["target_binding"],
                            "generation_id": pinned_state["generation_id"], **source_fields}
                stale_source = {**source_value, "sha256": "0" * 64} if isinstance(source_value, dict) else "0" * 64
                refusals = []
                for key, value in [("target_binding", "0" * 64), ("generation_id", "stale-generation"),
                                   (source_field, stale_source)]:
                    stale = {**expected, key: value}
                    response = request("tools/call", {"name": "run_yaxunit_tests", "arguments": {
                        "project_name": "WorkerAcceptanceTests", "tests": ["Тесты_Оснастка.ПроверкаСложения"],
                        "expected_delivery": stale, "update_database": False}})
                    harness.require(response["result"].get("isError") is True,
                                    "stale delivery is rejected before a test client starts")
                    failure = harness.unwrap(response, allow_error=True)
                    harness.require(failure.get("error_code") == "INVALID_ARGUMENT"
                                    and "Assigned delivery is not current" in failure.get("message", ""),
                                    "the native test runner rejects the specific stale delivery")
                    refusals.append({"changed_field": key, "failure": failure})
                result["pinned_delivery_guard"] = {"observed": pinned_state, "expected": expected,
                                                   "refusals": refusals}
                assigned_delivery = expected
                if profile.get("verify_worker_evidence", False):
                    missing = specification("Тесты_Оснастка.ПроверкаСложения")
                    missing["assignment"].pop("expected_delivery")
                    rejected = request("tools/call", {"name": "agent_worker", "arguments": {
                        "action": "submit", "specification": missing}})
                    harness.require(rejected["result"].get("isError") is True,
                                    "new native assignment requires an architect delivery pin")
                    wrong = specification("Тесты_Оснастка.ПроверкаСложения")
                    wrong["assignment"]["expected_delivery"]["generation_id"] = "stale-worker-generation"
                    current_job = worker({"action": "submit", "specification": wrong})["job_id"]
                    refused = terminal(current_job)
                    harness.require(refused["status"] == "COMPLETED"
                                    and refused["result"]["verification"]["complete"] is False,
                                    "worker completion preserves incomplete native test acceptance")
                    audit = request("tools/call", {"name": "agent_worker", "arguments": {
                        "action": "audit", "job_id": current_job,
                        "audit": {"verdict": "accepted", "artifact_sha256": "0" * 64, "elapsed_ms": 0}}})
                    harness.require(audit["result"].get("isError") is True,
                                    "actual MCP audit refuses a worker with missing primary tests")
                    result["worker_test_evidence"] = {"missing_pin_rejected": rejected,
                                                      "stale_pin_worker": refused, "acceptance_rejected": audit}
                    current_job = None
                harness.require(not client_details(output), "stale delivery never opened an interactive client")
                harness.write(output / "native-yaxunit.json", result)
            if profile.get("verify_controlled_delivery", False):
                initial = call("edt_infobase_state", {**identity_arguments, "source_receipt": True})
                protected_before = {}
                for name in ["src", "DT-INF", ".settings", ".project"]:
                    source = project / name
                    files = [source] if source.is_file() else source.rglob("*") if source.is_dir() else []
                    for file in files:
                        if file.is_file() and file != project / module:
                            protected_before[file.relative_to(project).as_posix()] = harness.sha(file)
                controlled = specification("Тесты_Оснастка.ПроверкаСложения")
                controlled["assignment"].pop("expected_delivery", None)
                controlled["assignment"]["delivery"] = {
                    "mode": "native_extension", "target_binding": initial["target_binding"],
                    **source_identity.fields(initial["source_receipt"], initial=True)}
                controlled["assignment"]["parent_project"] = {
                    "project_path": str(output / "projects/CpUpgradeForms"), "read_files": []}
                controlled["assignment"]["write_files"] = [module]
                controlled["allowed_tools"] = ["read_file", "write_file", "edt_update_extension", "run_yaxunit_tests", "ask_architect"]
                controlled["profile"] = "code"
                controlled["task"] = "DELIVER_NATIVE_FIXTURE|WorkerAcceptanceTests|" + module
                controlled_reports_before = reports()
                if not connection_only:
                    controlled["task"] += "|Тесты_Оснастка.ПроверкаСложения"
                controlled["max_steps"] = 6
                controlled["timeout_ms"] = 180000
                current_job = worker({"action": "submit", "specification": controlled})["job_id"]
                outcome = terminal(current_job)
                result["controlled_delivery"] = {"initial": initial, "worker": outcome,
                                                  "protected_before": protected_before}
                harness.write(output / "native-yaxunit.json", result)
                harness.require(outcome["status"] == "COMPLETED", "controlled native delivery worker completed")
                evidence = outcome["result"]["verification"]
                harness.require(evidence["complete"] is (not connection_only) and "delivery_receipt" in evidence
                                and not evidence.get("requires_state_verification", False),
                                "native delivery and assigned test completion match the authorized scenario")
                current = call("edt_infobase_state", {**identity_arguments, "source_receipt": True})
                pin = evidence["expected_delivery"]
                harness.require(current["configuration_synchronized"] is True
                                and pin["target_binding"] == current["target_binding"]
                                and pin["generation_id"] == current["generation_id"]
                                and all(pin.get(key) == value for key, value in
                                        source_identity.fields(current["source_receipt"]).items()),
                                "independent native observation confirms the worker delivery pin")
                harness.require(current["generation_id"] != initial["generation_id"],
                                "worker source change produces a new deployed generation")
                harness.require("CONTROLLED_DELIVERY_FIXTURE" in (project / module).read_text(encoding="utf-8-sig")
                                and harness.sha(project / module) != before_source,
                                "worker changed the real assigned test module through its tools")
                protected_after = {name: harness.sha(project / name) for name in protected_before}
                harness.require(protected_after == protected_before
                                and current["source_receipt"]["files"] == initial["source_receipt"]["files"],
                                "unassigned project sources preserved without new undeclared files")
                accepted = None
                if connection_only:
                    accepted = request("tools/call", {"name": "agent_worker", "arguments": {
                        "action": "audit", "job_id": current_job,
                        "audit": {"verdict": "accepted", "artifact_sha256": "0" * 64, "elapsed_ms": 0}}})
                    harness.require(accepted["result"].get("isError") is True,
                                    "delivery-only work cannot be accepted without the assigned tests")
                else:
                    created = reports() - controlled_reports_before
                    harness.require(len(created) == 1, "one positive primary report belongs to the controlled workflow")
                    report_file = next(iter(created))
                    primary = json.loads(report_file.read_text(encoding="utf-8"))
                    harness.require(primary.get("project_name") == "WorkerAcceptanceTests"
                                    and primary.get("runtime_project_name") == "CpUpgradeForms",
                                    "controlled positive test uses its assigned child and parent")
                    case = {"kind": "positive", "test": "Тесты_Оснастка.ПроверкаСложения", "job_id": current_job,
                            "worker_result": outcome, "native_result": str(report_file),
                            "native_sha256": harness.sha(report_file), "native": primary}
                    accept_positive(case, primary)
                    result["cases"].append(case)
                harness.require(not client_details(output), "controlled delivery did not start an interactive client")
                before_source = harness.sha(project / module)
                assigned_delivery = pin
                result["controlled_delivery"].update(after=current, protected_after=protected_after, premature_acceptance=accepted)
                harness.write(output / "native-yaxunit.json", result)
                current_job = None
            result["verification_scope"] = "native_extension_reload_and_connection_cleanup" if connection_only else "native_extension_reload_and_yaxunit"
        if connection_only:
            harness.require(not result["clients_after_binding"], "no interactive 1C test client started")
            harness.require(bool(result["agents_after_binding"]), "native Designer agent was actually opened")
            result["status"] = "passed"
            return result
        for kind, test in [("positive", "Тесты_Оснастка.ПроверкаСложения"),
                           ("expected_failure", "Тесты_Оснастка.КонтрольОшибки"),
                           ("cancel", "Тесты_Оснастка.ПроверкаСложения")]:
            if kind == "positive" and profile.get("verify_controlled_delivery", False):
                continue
            existing = reports()
            current_job = worker({"action": "submit", "specification": specification(test)})["job_id"]
            case = {"kind": kind, "test": test, "job_id": current_job}
            result["cases"].append(case)
            harness.write(output / "native-yaxunit.json", result)
            if kind == "cancel":
                case["observed_client_pids"] = wait_until(lambda: owned_clients(output), 90,
                                                          "Owned 1C client process was not observed")
                if profile.get("verify_worker_progress", False):
                    status = worker({"action": "status", "job_id": current_job})
                    case["progress_before_cancel"] = status["progress"]
                    case["metrics_before_cancel"] = status["metrics"]
                    if profile.get("verify_live_worker_metrics", False):
                        progress = status["progress"]
                        metrics = status["metrics"]
                        harness.require(progress["phase"] == "running_tests"
                                        and progress["active_tools"] == ["run_yaxunit_tests"]
                                        and metrics["durations_complete"] is False
                                        and metrics["tool_calls"] > metrics["tool_settled_calls"],
                                        "the active test is included in the live, incomplete interval")
                case["cancel_reply"] = worker({"action": "cancel", "job_id": current_job})
            case["worker_result"] = terminal(current_job)
            created = wait_until(lambda: reports() - existing, 30, "Native test receipt was not saved")
            harness.require(len(created) == 1, "one native report belongs to the serialized worker invocation")
            report_file = next(iter(created))
            body = json.loads(report_file.read_text(encoding="utf-8"))
            case.update(native_result=str(report_file), native_sha256=harness.sha(report_file), native=body)
            case["clients_after_native_result"] = client_details(output)
            harness.require(body.get("project_name") == "WorkerAcceptanceTests", "native child project identity")
            harness.require(body.get("runtime_project_name") == "CpUpgradeForms", "native parent project identity")
            if kind == "positive":
                accept_positive(case, body)
            elif kind == "expected_failure":
                harness.require(body.get("tests_verified") is False and body.get("tests_total") == 1,
                                "expected native failure is reported")
                harness.require(body.get("status") == "failed", "failed test cannot be accepted")
            else:
                harness.require(body.get("error_code") == "PROCESS_CANCELLED", "native process cancellation propagated")
                if profile.get("verify_live_worker_metrics", False):
                    metrics = case["worker_result"]["metrics"]
                    harness.require(metrics["frozen"] is True and metrics["durations_complete"] is True
                                    and metrics["tool_calls"] == metrics["tool_settled_calls"],
                                    "the cancelled test is settled in the frozen interval")
            wait_until(lambda: not owned_clients(output), 20, "Owned 1C client remains alive")
            harness.require(harness.sha(project / module) == before_source, "test sources preserved")
            if kind == "cancel":
                case["state_audit"] = worker({"action": "audit", "job_id": current_job,
                                              "audit": {"verdict": "rejected", "artifact_sha256": case["native_sha256"],
                                                        "elapsed_ms": 0, "state_verified": True}})
            harness.write(output / "native-yaxunit.json", result)
            current_job = None
        result["status"] = "passed"
        return result
    except Exception as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        result["native_stage_elapsed_ms"] = (time.perf_counter_ns() - verification_started) / 1_000_000
        if current_job is not None:
            worker({"action": "cancel", "job_id": current_job})
        clients = owned_clients(output)
        result["clients_before_cleanup"] = client_details(output)
        result["forced_cleanup"] = []
        for pid in clients:
            cleanup = subprocess.run(["taskkill.exe", "/PID", str(pid), "/T", "/F"],
                                     capture_output=True, text=True, creationflags=subprocess.CREATE_NO_WINDOW)
            result["forced_cleanup"].append({"pid": pid, "exit_code": cleanup.returncode})
        if clients:
            time.sleep(1)
            clients = owned_clients(output)
        result["residual_client_pids"] = clients
        if clients or result["forced_cleanup"]:
            result["status"] = "cleanup_required"
        harness.write(output / "native-yaxunit.json", result)
        if result["status"] == "cleanup_required" and sys.exc_info()[0] is None:
            raise RuntimeError("Native client cleanup required a forced fallback")


def run(profile_file, output, *, connection_only=False, allow_client_window=False):
    if not connection_only and not allow_client_window:
        raise ValueError("An explicitly authorized 1C client-window session is required")
    output = output.resolve()
    outcome = harness.run(profile_file.resolve(), output, prepare,
                          partial(verify, connection_only=connection_only))
    remaining = []
    deadline = time.monotonic() + 20
    while time.monotonic() < deadline:
        remaining = process_details(output)
        if not remaining:
            break
        time.sleep(0.5)
    harness.write(output / "service-cleanup.json", {"remaining_processes": remaining,
                                                        "all_owned_processes_stopped": not remaining})
    if remaining:
        outcome["status"] = "failed"
        outcome["error"] = "Owned native service remains after EDT shutdown"
        harness.write(output / "result.json", outcome)
    return outcome


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--allow-client-window", action="store_true")
    parser.add_argument("--connection-only", action="store_true",
                        help="Check native connection cleanup without starting an interactive test client")
    args = parser.parse_args()
    if not args.allow_client_window and not args.connection_only:
        parser.error("An explicitly authorized 1C client-window session is required")
    outcome = run(args.profile, args.output, connection_only=args.connection_only,
                  allow_client_window=args.allow_client_window)
    raise SystemExit(0 if outcome["status"] == "passed" else 1)

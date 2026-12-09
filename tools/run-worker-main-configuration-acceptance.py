"""Prepare and verify an isolated behavioral native_configuration worker fixture.

Preparation, process launch and native verification are separate commands. Native
verification requires the recorded owned session and explicit client authorization.
"""

import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from threading import Barrier, Event
import time
import urllib.request
import urllib.error
import uuid
import xml.etree.ElementTree as ET


TOOLS = Path(__file__).resolve().parent
UPGRADE = TOOLS.parents[2]
sys.path.insert(0, str(TOOLS))
import source_identity
from validation_process import owned_stand_root


def load(name, path):
    specification = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(specification)
    specification.loader.exec_module(module)
    return module


harness = load("main_acceptance_shared", TOOLS / "run-worker-acceptance.py")
native = load("main_acceptance_native", TOOLS / "run-worker-yaxunit-acceptance.py")
launcher = load("main_acceptance_launcher", UPGRADE / "run_gui_stand.py")
probe = load("main_acceptance_probe", UPGRADE / "eclipse-ui-probe/run_probe.py")
fixture_provider = load("main_acceptance_provider_control", TOOLS / "worker-pilot/main_configuration_provider.py")
MAIN = "CpUpgradeForms"
ORACLE = "WorkerAcceptanceTests"
SECONDARY = "CpUpgradeFormsOther"
MAIN_MODULE = "src/CommonModules/NativeMainOracle/Module.bsl"
ORACLE_MODULE = "src/CommonModules/Тесты_NativeMain/Module.bsl"
POSITIVE = "Тесты_NativeMain.ПроверкаСуммы"
EXPECTED_FAILURE = "Тесты_NativeMain.ПреднамереннаяОшибка"
CANCEL = "Тесты_NativeMain.ОжиданиеОтмены"
FIXTURE = TOOLS / "worker-pilot/native-main-fixture"
TERMINAL = {"WAITING_ARCHITECT", "COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT", "INTERRUPTED"}


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def require_unlinked(path):
    harness.require(not any(part.is_symlink() or part.is_junction() for part in [path, *path.parents]),
                    "linked receipt and project paths are forbidden")


def source_manifest(project, *, metrics=None):
    """Record the same source roots used by SourceReceipt, with no filesystem cache."""
    began = time.perf_counter_ns()
    require_unlinked(project)
    for path in project.rglob("*"):
        require_unlinked(path)
    paths = []
    for name in ["src", "DT-INF", ".settings", ".project"]:
        root = project / name
        if root.is_file():
            paths.append(root)
        elif root.is_dir():
            paths.extend(root.rglob("*"))
    result = {path.relative_to(project).as_posix(): harness.sha(path)
              for path in sorted(paths) if path.is_file()}
    if metrics is not None:
        metrics.update(wall_ms=(time.perf_counter_ns() - began) / 1_000_000,
                       files=len(result), reader="independent_python_full_manifest")
    return result


def approved_main_seed(profile):
    receipt_name = profile.get("main_seed_receipt")
    expected_hash = profile.get("main_seed_receipt_sha256")
    harness.require(isinstance(receipt_name, str) and bool(receipt_name.strip())
                    and isinstance(expected_hash, str) and re.fullmatch("[a-f0-9]{64}", expected_hash) is not None,
                    "an explicitly pinned approved main seed receipt is required")
    receipt_path = Path(receipt_name).absolute()
    require_unlinked(receipt_path)
    content = receipt_path.read_bytes()
    harness.require(hashlib.sha256(content).hexdigest() == expected_hash, "approved main seed receipt changed")
    receipt = json.loads(content.decode("utf-8"))
    harness.require(isinstance(receipt, dict) and type(receipt.get("schema_version")) is int
                    and receipt["schema_version"] == 1 and receipt.get("status") == "approved_for_isolated_bootstrap"
                    and receipt.get("project_name") == MAIN and isinstance(receipt.get("project"), str)
                    and isinstance(receipt.get("sources"), dict) and bool(receipt["sources"]),
                    "approved main seed receipt schema, status and project must match")
    project = Path(receipt["project"])
    harness.require(project.is_absolute(), "approved main seed project path must be absolute")
    require_unlinked(project)
    project = project.resolve(strict=True)
    sources = source_manifest(project)
    harness.require(sources == receipt["sources"], "approved main seed source membership or bytes changed")
    description = ET.parse(project / ".project").getroot()
    harness.require(description.tag == "projectDescription" and description.findtext("name") == MAIN,
                    "approved main seed .project must name the exact main project")
    return project, {"receipt_path": str(receipt_path.resolve(strict=True)), "receipt_sha256": expected_hash,
                     "approved_receipt": receipt}


def add_module(project, name, identity):
    directory = project / "src/CommonModules" / name
    directory.mkdir(parents=True, exist_ok=False)
    shutil.copyfile(FIXTURE / name / "Module.bsl", directory / "Module.bsl")
    (directory / (name + ".mdo")).write_text(
        '<?xml version="1.0" encoding="UTF-8"?>\n'
        '<mdclass:CommonModule xmlns:mdclass="http://g5.1c.ru/v8/dt/metadata/mdclass" uuid="' + identity + '">\n'
        '  <name>' + name + '</name>\n  <server>true</server>\n'
        '  <externalConnection>true</externalConnection>\n  <clientOrdinaryApplication>true</clientOrdinaryApplication>\n'
        '  <serverCall>false</serverCall>\n</mdclass:CommonModule>\n', encoding="utf-8")
    configuration = project / "src/Configuration/Configuration.mdo"
    content = configuration.read_text(encoding="utf-8-sig")
    harness.require(content.count("</mdclass:Configuration>") == 1, "one fixture configuration root")
    reference = "  <commonModules>CommonModule." + name + "</commonModules>"
    anchor = "</commonModules>" if "</commonModules>" in content else "</roles>"
    if anchor in content:
        insertion = content.rindex(anchor) + len(anchor)
        content = content[:insertion] + "\n" + reference + content[insertion:]
    else:
        content = content.replace("</mdclass:Configuration>", reference + "\n</mdclass:Configuration>")
    configuration.write_text(content, encoding="utf-8")


def install_fixture(output, *, main_seed=None):
    projects = output / "native/projects"
    if main_seed is not None:
        harness.write(output / "main-configuration-fixture.json", {"schema_version": 1,
                      "scope": "native_configuration_acceptance", "worker_admitted": False,
                      "stage": "approved_main_seed_copied", "main_seed": main_seed})
    add_module(projects / MAIN, "NativeMainOracle", "ff3ee9d5-09f8-4c91-b880-cb1f877fe59b")
    add_module(projects / ORACLE, "Тесты_NativeMain", "30ebc6b3-294b-49d7-b00a-3cbf4a4c734e")
    for project in [MAIN, ORACLE]:
        harness.write(projects / project / "worker-context.json", {
            "configuration": "Synthetic CpUpgradeForms with an independently prepared WorkerAcceptanceTests oracle.",
            "platform": "EDT 2026.2.2, isolated file infobase and installed 1C 8.3.27.2342.",
            "rules": "Change only the assigned main calculation. Preserve the separately deployed oracle and all protected sources."})
    fixture = {"schema_version": 1, "scope": "native_configuration_acceptance", "worker_admitted": False,
               "main_project": str(projects / MAIN), "oracle_project": str(projects / ORACLE),
               "base": str(output / "native/home/test-bases/yax/base"),
               "initial_module_sha256": harness.sha(projects / MAIN / MAIN_MODULE),
               "oracle_module_sha256": harness.sha(projects / ORACLE / ORACLE_MODULE),
               "sources": {name: source_manifest(projects / name) for name in [MAIN, ORACLE]}}
    if main_seed is not None:
        fixture["main_seed"] = main_seed
    harness.write(output / "main-configuration-fixture.json", fixture)
    return fixture


def prepare(profile_file):
    profile = read(profile_file)
    main_source, seed = approved_main_seed(profile)
    output = Path(profile["output"]).resolve()
    harness.require(not output.is_relative_to(main_source), "private output must be outside the approved main seed")
    mcp_port = profile.get("mcp_port", 8946)
    worker_port = profile.get("provider_port", 8947)
    chat_port = profile.get("chat_provider_port")
    workbench = chat_port is not None
    if workbench and (type(worker_port) is not int or not 1024 <= worker_port <= 65535
                      or worker_port in (mcp_port, chat_port)):
        raise ValueError("Separate loopback ports are required for chat, worker and MCP")
    session = launcher.prepare(Path(profile["plan"]), Path(profile["package_gate"]), output,
                               output / "probe", Path(profile["probe_jar"]), headless=not workbench,
                               mcp_port=mcp_port, provider_port=chat_port if workbench else worker_port)
    native.prepare(Path(profile["plan"]).resolve().parent, output / "native", main_project_source=main_source)
    seed["copied_sources"] = source_manifest(output / "native/projects" / MAIN)
    harness.require(seed["copied_sources"] == seed["approved_receipt"]["sources"], "copied main seed differs from its approval")
    fixture = install_fixture(output, main_seed=seed)
    shutil.copytree(output / "native/workspace/.metadata", output / "workspace/.metadata", dirs_exist_ok=True)
    effective = read(output / "effective-plan.json")
    projects = output / "native/projects"
    home = output / "native/home"
    launcher.property_argument(effective["command"], "user.home", home)
    launcher.property_argument(effective["command"], "osgi.user.area", (home / "user").as_uri())
    effective["environment_overrides"].update({"HOME": str(home), "USERPROFILE": str(home),
                                              "HOMEDRIVE": home.drive, "HOMEPATH": str(home)[len(home.drive):],
                                              "APPDATA": str(home / "AppData/Roaming"),
                                              "LOCALAPPDATA": str(home / "AppData/Local")})
    launcher.property_argument(effective["command"], "codepilot.worker.projectRoot", projects)
    imports = [projects / MAIN, projects / ORACLE]
    provider = TOOLS / "worker-pilot/main_configuration_provider.py"
    if workbench:
        secondary_project = projects / SECONDARY
        shutil.copytree(main_source, secondary_project)
        project_file = secondary_project / ".project"
        description = ET.parse(project_file)
        description.getroot().find("name").text = SECONDARY
        description.write(project_file, encoding="utf-8", xml_declaration=True)
        harness.write(secondary_project / "worker-context.json", {
            "configuration": "Second synthetic project used to check EDT's worker admission and cancellation.",
            "platform": "Private EDT workspace and an independent file infobase.",
            "rules": "Keep the main project's sources, jobs and base separate."})
        secondary_base = output / "native/home/test-bases/other/base"
        secondary_base.mkdir(parents=True)
        base_file = "1Cv8.1CD"
        shutil.copy2(Path(fixture["base"]) / base_file, secondary_base / base_file)
        harness.require(harness.sha(Path(fixture["base"]) / base_file) == harness.sha(secondary_base / base_file),
                        "the second synthetic base is an independent byte-identical starting point")
        fixture["secondary"] = {"project": SECONDARY, "base": str(secondary_base),
                                "source_manifest": source_manifest(secondary_project)}
        harness.write(output / "main-configuration-fixture.json", fixture)
        imports.extend([secondary_project, output / "projects/WorkerPilot"])
        harness.configure_fixture_provider(output, f"http://127.0.0.1:{worker_port}/v1",
                                           "synthetic-tool-model", "runtime",
                                           request_timeout_ms=profile.get("worker_request_timeout_ms", 10000))
        session.update(worker_fixture_provider={"port": worker_port, "path": str(provider),
                                               "sha256": harness.sha(provider)},
                       scope="One isolated workspace for workbench and native main-configuration acceptance")
    else:
        session.update(mock_provider=str(provider), mock_provider_sha256=harness.sha(provider),
                       scope="Isolated behavioral native_configuration worker acceptance with an immutable dependent oracle")
    launcher.property_argument(effective["command"], "codepilot1c.workspace.importProjects",
                               os.pathsep.join(str(path) for path in imports))
    harness.write(output / "effective-plan.json", effective)
    harness.write(output / "result.json", session)
    return session


class Client:
    def __init__(self, session, output):
        self.session = session
        self.output = output
        (self.output / "mcp").mkdir(parents=True, exist_ok=True)
        self.helper = harness.load("main_acceptance_http", Path(session["http_helper"]))
        self.authorization = "Bearer " + (Path(session["output"]) / "security/bearer-token").read_text(encoding="ascii")
        self.sequence = 0
        self.mcp_session = None

    def request(self, method, parameters):
        self.sequence += 1
        payload = {"jsonrpc": "2.0", "id": self.sequence, "method": method, "params": parameters}
        response, updated = self.helper._post(self.session["mcp_endpoint"], payload, self.authorization, 180, self.mcp_session)
        self.mcp_session = updated or self.mcp_session
        harness.write(self.output / "mcp" / (str(self.sequence).zfill(4) + ".json"), {"request": payload, "response": response})
        return response

    def call(self, name, arguments, *, allow_error=False):
        return harness.unwrap(self.request("tools/call", {"name": name, "arguments": arguments}), allow_error=allow_error)

    def worker(self, arguments):
        return self.call("agent_worker", arguments)

    def initialize(self, name):
        response = self.request("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                                                "clientInfo": {"name": name, "version": "1"}})
        harness.require("result" in response and "error" not in response and self.mcp_session,
                        "the exact isolated host must accept MCP initialization")
        self.helper._post(self.session["mcp_endpoint"], {"jsonrpc": "2.0", "method": "notifications/initialized"},
                          self.authorization, 30, self.mcp_session)

    def native_readiness(self, project):
        response = self.request("tools/call", {"name": "edt_infobase_state", "arguments": {
            "project": project, "delivery_identity": True, "source_receipt": False}})
        body = response.get("result", {})
        if body.get("isError") is True and body.get("content") == [
                {"type": "text", "text": "Error: native_delivery_identity_unavailable"}]:
            return {"snapshot_stable": False, "generation_available": False,
                    "reason": "native_delivery_identity_unavailable"}
        return harness.unwrap(response)

    def terminal(self, job):
        deadline = time.monotonic() + 240
        while time.monotonic() < deadline:
            state = self.worker({"action": "status", "job_id": job})
            if state["status"] in TERMINAL:
                return self.worker({"action": "result", "job_id": job})
            time.sleep(min(2, max(0, deadline - time.monotonic())))
        raise TimeoutError("The isolated main worker did not settle")

    def wait_for_pretest_gate(self, job, gate):
        def ready():
            state = self.worker({"action": "status", "job_id": job})
            if state["status"] in TERMINAL:
                diagnostic = {"job_id": job, "phase": "before_pre_test_gate", "worker_status": state}
                try:
                    diagnostic["worker_result"] = self.worker({"action": "result", "job_id": job})
                except Exception as failure:
                    diagnostic["result_error"] = {"type": type(failure).__name__, "message": str(failure)}
                path = self.output / "pre-test-worker-terminal.json"
                harness.write(path, diagnostic)
                raise RuntimeError("The owned main worker became " + state["status"]
                                   + " before its pre-test gate; diagnostic saved at " + str(path))
            return (gate / "ready.json").is_file()

        native.wait_until(ready, 150, "the actual main delivery did not reach its pre-test gate")

    def observe(self, project, *, source_observation_strategy=None, source_format=None):
        arguments = {"project": project, "delivery_identity": True, "source_receipt": True}
        if source_format is not None:
            arguments["source_format"] = source_format
        if source_observation_strategy is not None:
            harness.require(source_observation_strategy in {
                "double_content_capture", "native_bracketed_single_content_capture"},
                "a supported source observation strategy is required")
            arguments["source_observation_strategy"] = source_observation_strategy
        value = self.call("edt_infobase_state", arguments)
        harness.require(value.get("configuration_synchronized") is True and value.get("source_snapshot_stable") is True
                        and value.get("generation_available") is True and value.get("source_receipt", {}).get("complete") is True,
                        "complete synchronized native source/generation checkpoint for " + project)
        return value


def checkpoint(client):
    return {name: client.observe(name) for name in [MAIN, ORACLE]}


def unchanged_oracle(before, after):
    for key in ["generation_id", "target_binding"]:
        harness.require(before[key] == after[key], "the independent oracle retains " + key)
    harness.require(source_identity.receipt_value(before["source_receipt"]) == source_identity.receipt_value(after["source_receipt"]),
                    "the independent oracle source receipt remains unchanged")


def specification(project, test, *, delivery=None, expected=None):
    assignment = {"schema_version": 1,
                  "architecture": "Preserve the main exported function and the separately deployed immutable test extension.",
                  "configuration": "Synthetic main configuration and an independent dependent YAxUnit extension.",
                  "bsp": "This isolated fixture has no BSP dependency.",
                  "rules": ("The only permitted source edit changes the main arithmetic from subtraction to addition." if delivery else
                            "Read the declared assignment and input files. Source edits are forbidden."),
                  "acceptance_criteria": "Verify the exact native oracle test with complete source, delivery and primary JUnit lineage.",
                  "read_files": [MAIN_MODULE], "write_files": [MAIN_MODULE] if delivery else [], "tests": [test]}
    assignment = harness.versioned_assignment(assignment, project)
    if delivery:
        assignment["delivery"] = {"mode": "native_configuration", "target_binding": delivery["target_binding"],
                                  **source_identity.fields(delivery["source_receipt"], initial=True),
                                  "initial_generation_id": delivery["generation_id"]}
    if expected:
        assignment["expected_delivery"] = dict(expected)
    return {"request_id": "main-native-" + uuid.uuid4().hex,
            "task": ("DELIVER_MAIN_CONFIGURATION_FIXTURE|" if delivery else "RUN_YAX_FIXTURE|") + MAIN + "|" + test,
            "project_path": str(project), "profile": "code" if delivery else "qa", "provider_id": "fixture",
            "model": "synthetic-tool-model", "allowed_tools": (["read_file", "write_file", "edt_diagnostics"] if delivery else ["read_file"])
            + ["run_yaxunit_tests", "ask_architect"], "assignment": assignment,
            "input_files": [MAIN_MODULE, "worker-context.json"], "max_steps": 8, "timeout_ms": 210000,
            "experiment_arm": "native-main-configuration", "attempt": 1}


def primary_report(path, output, test, kind):
    path = path.resolve(strict=True)
    run_root = (output / "workspace/.codepilot/runs/yaxunit").resolve(strict=True)
    harness.require(path.parent.parent == run_root and path.name == "result.json", "primary native report belongs to this owned run")
    body = read(path)
    harness.require(body.get("project_name") == MAIN and body.get("runtime_project_name") == MAIN,
                    "tests execute on the assigned main project")
    evidence = {"native_result": str(path), "native_sha256": harness.sha(path), "native": body}
    if kind == "cancel":
        harness.require(body.get("error_code") == "PROCESS_CANCELLED", "actual owned native process cancellation propagated")
        return evidence
    junit = Path(body["junit_xml_path"]).resolve(strict=True)
    harness.require(junit.parent == path.parent and junit.name == "junit.xml", "fresh primary JUnit belongs to this exact native invocation")
    cases = list(ET.parse(junit).getroot().iter("testcase"))
    identity = cases[0].get("classname", "").split(".", 1)[0] + "." + cases[0].get("name", "") if len(cases) == 1 else ""
    harness.require(len(cases) == 1 and identity == test and cases[0].get("context") == "Сервер"
                    and not list(cases[0].iter("skipped")) and body.get("tests_total") == 1,
                    "exactly one selected, named, unskipped primary test")
    failures = list(cases[0].iter("failure")) + list(cases[0].iter("error"))
    positive = kind == "positive"
    harness.require((not failures) is positive and body.get("tests_verified") is positive,
                    "primary JUnit proves the intended " + kind + " outcome")
    if not positive:
        harness.require(body.get("status") == "failed" and body.get("tests_failed") == 1,
                        "the intentional red result is a real failed test")
    evidence.update(junit_file=str(junit), junit_sha256=harness.sha(junit))
    return evidence


def verify_delivery(worker_result, before, after, expected_sources, *, source_manifest_metrics=None):
    harness.require(worker_result["status"] == "COMPLETED", "behavioral main worker completed")
    evidence = worker_result["result"]["verification"]
    receipt = evidence["delivery_receipt"]
    native_result = receipt["native_result"]
    pin = evidence["expected_delivery"]
    harness.require(evidence.get("complete") is True and not evidence.get("requires_state_verification", False),
                    "worker has complete pinned native evidence")
    harness.require(native_result.get("engine") == "EDT.OnDemandSynchronizationStrategy.doUpdateInfobase"
                    and native_result.get("updated") is True and native_result.get("update_mode") == "incremental"
                    and native_result.get("delivery_scope") == "main_configuration"
                    and native_result.get("project_name") == MAIN and native_result.get("target_binding") == before["target_binding"]
                    and native_result.get("generation_before") == before["generation_id"],
                    "worker used the approved incremental main-only native entry")
    harness.require(pin == {"target_binding": after["target_binding"], "generation_id": after["generation_id"],
                            **source_identity.fields(after["source_receipt"])}
                    and before["generation_id"] != after["generation_id"]
                    and source_identity.receipt_value(before["source_receipt"]) != source_identity.receipt_value(after["source_receipt"]),
                    "a changed main source revision produced the exact new native generation")
    harness.require(receipt["expected_delivery"] == pin
                    and receipt["policy"] == {"mode": "native_configuration", "target_binding": before["target_binding"],
                                              **source_identity.fields(before["source_receipt"], initial=True),
                                              "initial_generation_id": before["generation_id"]},
                    "the native receipt retains the architect's exact initial policy and resulting pin")
    lineage = receipt["generation_lineage"]
    harness.require(len(lineage) == 1 and lineage[0]["generation_before"] == before["generation_id"]
                    and lineage[0]["generation_after"] == after["generation_id"], "one exact initial-to-delivered generation transition")
    protected = receipt.get("protected_source_identity")
    if protected is not None:
        source_identity.validate(protected)
    harness.require(source_identity.receipt_value(receipt["initial_observation"]["source_receipt"]) == source_identity.receipt_value(before["source_receipt"])
                    and (protected is not None or len(receipt.get("protected_source_sha256", "")) == 64),
                    "main receipt carries complete initial and protected source lineage")
    harness.require(source_manifest(Path(evidence["project_path"]), metrics=source_manifest_metrics) == expected_sources,
                    "all protected main source bytes and source membership are preserved")
    if "source_identity" in pin:
        root = Path(evidence["project_path"])
        leaves = {name: ((root / name).stat().st_size, digest) for name, digest in expected_sources.items()}
        approved_identity = source_identity.validate(pin["source_identity"], full=True)
        harness.require(source_identity.identity(leaves, source_format=approved_identity["format"]) == approved_identity,
                        "independent Python manifest codec confirms the complete delivered source identity")
    return pin, evidence


def verify_workbench(session_file, session, record):
    probe_cli = UPGRADE / "eclipse-ui-probe/verify_ui_acceptance.py"
    output = record / "workbench"
    with (record / "workbench.log").open("wb") as log:
        completed = subprocess.run(
            [sys.executable, "-B", str(probe_cli), "--session", str(session_file), "--output", str(output)],
            stdout=log, stderr=subprocess.STDOUT, timeout=900,
            creationflags=subprocess.CREATE_NO_WINDOW)
    receipt = output / "result.json"
    harness.require(receipt.is_file() and completed.returncode == 0,
                    "workbench acceptance failed; inspect " + str(record / "workbench.log"))
    workbench = read(receipt)
    harness.require(workbench["status"] == "passed" and all(
        workbench[key] == session[key] for key in ["series_id", "pid", "package_version", "archive_sha256"]),
        "workbench acceptance is bound to the same running EDT and installed package")
    return {"path": str(receipt), "sha256": harness.sha(receipt), "passed": workbench["passed_count"]}


class DeliveryOverlap:
    def __init__(self):
        self.admission = Barrier(2, timeout=120)
        self.delivered = Barrier(2, timeout=65)
        self.cancelled = Event()
        self.failed = Event()

    def abort(self):
        self.failed.set()
        self.admission.abort()
        self.delivered.abort()
        self.cancelled.set()


def verify(session_file, *, allow_client_window=False, verify_mcp_deadline=False, overlap=None, cancel_leader=False):
    harness.require(allow_client_window, "an explicitly authorized native client session is required")
    session = read(session_file)
    output = Path(session["output"]).resolve(strict=True)
    harness.require(session.get("status") == "running" and session_file.resolve() == output / "result.json",
                    "the recorded owned session must be running")
    record = output / "main-acceptance"
    record.mkdir(exist_ok=False)
    result = {"status": "running", "verification_scope": "behavioral_native_configuration", "cases": [],
              "package_version": session["package_version"], "archive_sha256": session["archive_sha256"]}
    current_job = None
    client = Client(session, record)

    def save():
        harness.write(record / "result.json", result)

    def reports():
        return set((output / "workspace/.codepilot/runs/yaxunit").glob("*/result.json"))

    def fresh_report(previous):
        created = native.wait_until(lambda: reports() - previous, 30, "fresh primary native report was not saved")
        harness.require(len(created) == 1, "one primary native report belongs to the serialized invocation")
        return next(iter(created))

    try:
        if session.get("worker_fixture_provider") and overlap is None:
            result["workbench"] = verify_workbench(session_file, session, record)
            save()
        # This pins the real loaded package/process/series without touching workbench UI.
        probe_path, probe_result = probe.send(session_file, "session-identity")
        harness.require(probe_result.get("passed") is True, "owned probe confirms loaded package identity")
        result["session_probe"] = {"path": str(probe_path), "sha256": harness.sha(probe_path)}
        fixture = read(output / "main-configuration-fixture.json")
        required_projects = [MAIN, ORACLE]
        secondary = fixture.get("secondary")
        if secondary:
            harness.require(secondary["project"] == SECONDARY, "the independent synthetic project is required")
            required_projects.append(SECONDARY)

        def ready():
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            try:
                response = opener.open(session["mcp_endpoint"].removesuffix("/mcp") + "/health/ready", timeout=30)
            except urllib.error.HTTPError as pending:
                response = pending
            except (urllib.error.URLError, TimeoutError):
                return False
            with response:
                states = {item["name"]: item["state"] for item in json.loads(response.read()).get("projects", [])}
            return all(states.get(name) == "ready" for name in required_projects)

        native.wait_until(ready, 180, "native fixture models did not become ready")
        client.initialize("native-main-acceptance")
        main_project = output / "native/projects" / MAIN
        oracle_project = output / "native/projects" / ORACLE
        harness.require(not fixture["worker_admitted"] and source_manifest(main_project) == fixture["sources"][MAIN]
                        and source_manifest(oracle_project) == fixture["sources"][ORACLE], "prepared fixture sources match their frozen input")
        result["binding"] = client.call("connect_infobase", {"project_name": MAIN, "kind": "file", "database_path": fixture["base"],
                                                              "login": "stack-runner", "set_primary": True, "force": False})
        initial = client.call("edt_infobase_state", {"project": MAIN, "delivery_identity": True})
        if secondary:
            secondary_base = Path(secondary["base"]).resolve(strict=True)
            expected_base = (output / "native/home/test-bases/other/base").resolve(strict=True)
            harness.require(secondary_base == expected_base and secondary_base != Path(fixture["base"]).resolve(strict=True),
                            "the second binding targets its own private file base")
            result["secondary_binding"] = client.call("connect_infobase", {
                "project_name": SECONDARY, "kind": "file", "database_path": str(secondary_base),
                "login": "stack-runner", "set_primary": True, "force": False})
            secondary_state = client.call("edt_infobase_state", {"project": SECONDARY, "delivery_identity": True})
            harness.require(secondary_state.get("target_binding") and initial.get("target_binding")
                            and secondary_state["target_binding"] != initial["target_binding"],
                            "the two projects resolve distinct infobase bindings")
            result["secondary_before"] = {"binding": secondary_state["target_binding"],
                                          "data_sha256": harness.sha(secondary_base / "1Cv8.1CD")}
        bootstrap_path, bootstrap = probe.send(session_file, "native-main-bootstrap", timeout=300,
                         parameters={"acknowledgement": "owned-native-main-bootstrap-v1", "expected_binding": initial["target_binding"]})
        harness.require(bootstrap.get("passed") is True and bootstrap.get("native_main_bootstrap", {}).get("updated") is True,
                        "separate architect bootstrap established the initial native main baseline")
        result["bootstrap"] = {"path": str(bootstrap_path), "sha256": harness.sha(bootstrap_path), "result": bootstrap}
        delivery_args = {"extension_project": ORACLE, "base_project": MAIN, "keep_connected": True, "async": False}
        result["oracle_delivery"] = client.call("edt_update_extension", delivery_args)
        harness.require(result["oracle_delivery"].get("updated") is True, "independent oracle was delivered before admission")
        before = checkpoint(client)
        repeat = checkpoint(client)
        for name in [MAIN, ORACLE]:
            unchanged_oracle(before[name], repeat[name])
        result["initial_checkpoint"] = before
        sources = {name: source_manifest(output / "native/projects" / name) for name in [MAIN, ORACLE]}
        expected_sources = dict(sources[MAIN])
        source = (FIXTURE / "NativeMainOracle/Module.bsl").read_text(encoding="utf-8")
        expected_sources[MAIN_MODULE] = hashlib.sha256(source.replace("Левое - Правое", "Левое + Правое").encode("utf-8")).hexdigest()
        previous = reports()
        client.call("run_yaxunit_tests", {"project_name": MAIN, "tests": [POSITIVE], "expected_contexts": {POSITIVE: "Сервер"},
                                          "timeout_s": 120}, allow_error=True)
        result["baseline_red"] = primary_report(fresh_report(previous), output, POSITIVE, "baseline_red")
        baseline_state = checkpoint(client)
        for name in [MAIN, ORACLE]:
            unchanged_oracle(before[name], baseline_state[name])
        fixture["worker_admitted"] = True
        harness.write(output / "main-configuration-fixture.json", fixture)
        save()
        if overlap is not None:
            overlap.admission.wait()
        previous = reports()
        current_job = client.worker({"action": "submit", "specification": specification(main_project, POSITIVE, delivery=before[MAIN])})["job_id"]
        gate = output / "mock-requests/main-delivery"
        client.wait_for_pretest_gate(current_job, gate)
        ready = read(gate / "ready.json")
        harness.require(ready.get("phase") == "waiting"
                        and ready["request_sha256"] == harness.sha(gate / "request.json"), "one exact pending post-delivery provider request")
        pending = read(gate / "request.json")
        harness.require(not any(call.get("function", {}).get("name") == "run_yaxunit_tests"
                                for message in pending["messages"] for call in message.get("tool_calls", []))
                        and reports() == previous, "the immutable oracle test has not started before the independent checkpoint")
        pre_test = checkpoint(client)
        unchanged_oracle(before[ORACLE], pre_test[ORACLE])
        harness.require(pre_test[MAIN]["generation_id"] != before[MAIN]["generation_id"]
                        and source_identity.receipt_value(pre_test[MAIN]["source_receipt"])
                        != source_identity.receipt_value(before[MAIN]["source_receipt"])
                        and source_manifest(main_project) == expected_sources and source_manifest(oracle_project) == sources[ORACLE],
                        "the behavioral main generation is delivered while the oracle remains unchanged before testing")
        if overlap is not None:
            result["overlap"] = {"cancel_leader": cancel_leader, "post_delivery_observed_unix_s": time.time(),
                                 "worker_job_id": current_job, "ready_sha256": harness.sha(gate / "ready.json")}
            save()
            overlap.delivered.wait()
            if cancel_leader:
                verify_queued_second_project(client, output, secondary, result)
            else:
                harness.require(overlap.cancelled.wait(60) and not overlap.failed.is_set(),
                                "peer must cancel its own native test while this delivered job is pending")
        harness.require(client.worker({"action": "status", "job_id": current_job})["status"] == "RUNNING"
                        and time.time() < ready["deadline_unix_s"], "the pending worker and pre-test gate remain active")
        if overlap is not None:
            result["overlap"]["running_before_release_unix_s"] = time.time()
        fixture_provider.atomic_write(record / "pre-test-checkpoint.json", {"job_id": current_job, "checkpoint": pre_test,
                                     "ready_sha256": harness.sha(gate / "ready.json"), "observed_unix_s": time.time()})
        fixture_provider.atomic_write(gate / "release.json", {"ready_sha256": harness.sha(gate / "ready.json"),
                                      "checkpoint_sha256": harness.sha(record / "pre-test-checkpoint.json")})
        result["delivery_before_tests"] = pre_test
        result["pre_test_barrier"] = {"ready_sha256": harness.sha(gate / "ready.json"),
                                      "checkpoint_sha256": harness.sha(record / "pre-test-checkpoint.json"),
                                      "release_sha256": harness.sha(gate / "release.json")}
        save()
        positive = {"kind": "positive", "test": POSITIVE, "job_id": current_job, "worker_result": client.terminal(current_job)}
        positive.update(primary_report(fresh_report(previous), output, POSITIVE, "positive"))
        after = checkpoint(client)
        unchanged_oracle(before[ORACLE], after[ORACLE])
        for name in [MAIN, ORACLE]:
            unchanged_oracle(pre_test[name], after[name])
        pin, evidence = verify_delivery(positive["worker_result"], before[MAIN], after[MAIN], expected_sources)
        harness.require(source_manifest(oracle_project) == sources[ORACLE], "all independent oracle sources remain byte-for-byte unchanged")
        harness.require(len(evidence["receipts"]) == 1 and evidence["receipts"][0]["result_sha256"] == positive["native_sha256"]
                        and evidence["receipts"][0]["junit_sha256"] == positive["junit_sha256"]
                        and Path(evidence["receipts"][0]["result_file"]).resolve() == Path(positive["native_result"]).resolve()
                        and Path(evidence["receipts"][0]["junit_file"]).resolve() == Path(positive["junit_file"]).resolve()
                        and positive["native"].get("delivery_verified") is True and positive["native"].get("expected_delivery") == pin,
                        "worker acceptance uses this exact primary result and JUnit for the delivered main generation")
        positive["audit"] = client.worker({"action": "audit", "job_id": current_job, "audit": {
            "verdict": "accepted", "artifact_sha256": positive["native_sha256"], "elapsed_ms": 0}})
        harness.require(positive["audit"]["acceptance_status"] == "accepted", "actual acceptance entry accepts complete primary main evidence")
        result["cases"].append(positive)
        result["delivered_checkpoint"] = after
        current_job = None
        save()
        for kind, test in [("expected_failure", EXPECTED_FAILURE), ("cancel", CANCEL)]:
            previous = reports()
            current_job = client.worker({"action": "submit", "specification": specification(main_project, test, expected=pin)})["job_id"]
            case = {"kind": kind, "test": test, "job_id": current_job}
            result["cases"].append(case)
            save()
            if kind == "cancel":
                case["observed_client_pids"] = native.wait_until(lambda: native.owned_clients(output), 90, "owned native test client was not observed")
                case["cancel_observed_unix_s"] = time.time()
                case["cancel_reply"] = client.worker({"action": "cancel", "job_id": current_job})
            case["worker_result"] = client.terminal(current_job)
            case.update(primary_report(fresh_report(previous), output, test, kind))
            native.wait_until(lambda: not native.owned_clients(output), 20, "owned native client remains after settlement")
            case["clients_after_settlement"] = native.client_details(output)
            rejected = client.request("tools/call", {"name": "agent_worker", "arguments": {"action": "audit", "job_id": current_job,
                  "audit": {"verdict": "accepted", "artifact_sha256": case["native_sha256"], "elapsed_ms": 0}}})
            harness.require(rejected.get("result", {}).get("isError") is True, "incomplete or failed primary native tests cannot be accepted")
            case["acceptance_rejected"] = rejected
            stable = checkpoint(client)
            for name in [MAIN, ORACLE]:
                unchanged_oracle(after[name], stable[name])
                harness.require(source_manifest(output / "native/projects" / name) == (expected_sources if name == MAIN else sources[ORACLE]),
                                "source identity remains unchanged after " + kind)
            case["state_audit"] = client.worker({"action": "audit", "job_id": current_job, "audit": {
                "verdict": "rejected", "artifact_sha256": case["native_sha256"], "elapsed_ms": 0, "state_verified": True}})
            harness.require(case["state_audit"].get("acceptance_status") == "rejected", "negative case audit settles the actual worker queue")
            current_job = None
            save()
            if kind == "cancel" and overlap is not None and cancel_leader:
                result["overlap"]["cancel_settled_unix_s"] = time.time()
                overlap.cancelled.set()
        if verify_mcp_deadline:
            previous = reports()
            began = time.monotonic()
            reply = client.call("run_yaxunit_tests", {
                "project_name": MAIN, "tests": [CANCEL], "expected_contexts": {CANCEL: "Сервер"},
                "expected_delivery": pin, "timeout_s": 180})
            elapsed_ms = (time.monotonic() - began) * 1000
            case = primary_report(fresh_report(previous), output, CANCEL, "positive")
            harness.require(elapsed_ms >= 120_000 and reply.get("duration_ms", 0) >= 120_000,
                            "the real MCP response survives the previous 120-second host deadline")
            harness.require(reply == case["native"], "MCP and the primary report contain the same native result")
            native.wait_until(lambda: not native.owned_clients(output), 20, "long MCP test client remains")
            case.update(kind="mcp_deadline", test=CANCEL, wall_ms=elapsed_ms,
                        clients_after_settlement=native.client_details(output))
            result["cases"].append(case)
            stable = checkpoint(client)
            for name in [MAIN, ORACLE]:
                unchanged_oracle(after[name], stable[name])
            save()
        if secondary:
            secondary_after = client.call("edt_infobase_state", {"project": SECONDARY, "delivery_identity": True})
            result["secondary_after"] = {"binding": secondary_after.get("target_binding"),
                                         "data_sha256": harness.sha(secondary_base / "1Cv8.1CD")}
            harness.require(result["secondary_after"] == result["secondary_before"]
                            and source_manifest(output / "native/projects" / SECONDARY) == secondary["source_manifest"],
                            "delivery and tests preserved the second project's binding, database and sources")
        result["status"] = "passed"
        return result
    except BaseException as failure:
        if overlap is not None:
            overlap.abort()
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        diagnostic = record / "pre-test-worker-terminal.json"
        if diagnostic.is_file():
            result["pre_test_worker_terminal"] = {"path": str(diagnostic), "sha256": harness.sha(diagnostic)}
        raise
    finally:
        if current_job:
            gate = output / "mock-requests/main-delivery"
            try:
                if gate.is_dir() and not (gate / "release.json").exists():
                    fixture_provider.atomic_write(gate / "cancel.json", {"job_id": current_job, "cancelled_unix_s": time.time()})
            except Exception as gate_error:
                result["gate_cancel_error"] = {"type": type(gate_error).__name__, "message": str(gate_error)}
            try:
                result["cleanup_cancel"] = client.worker({"action": "cancel", "job_id": current_job})
                result["cleanup_worker"] = client.terminal(current_job)
                native.wait_until(lambda: not native.owned_clients(output), 20, "owned client did not settle during cleanup")
            except Exception as cleanup_error:
                result["cleanup_error"] = {"type": type(cleanup_error).__name__, "message": str(cleanup_error)}
        remaining = native.client_details(output)
        result["clients_before_forced_cleanup"] = remaining
        result["forced_cleanup"] = []
        for process in remaining:
            stopped = subprocess.run(["taskkill.exe", "/PID", str(process["ProcessId"]), "/T", "/F"],
                                     capture_output=True, text=True, creationflags=subprocess.CREATE_NO_WINDOW)
            result["forced_cleanup"].append({"pid": process["ProcessId"], "exit_code": stopped.returncode})
        if remaining:
            try:
                native.wait_until(lambda: not native.owned_clients(output), 10, "forced owned-client cleanup did not settle")
            except TimeoutError as cleanup_error:
                result["cleanup_error"] = {"type": type(cleanup_error).__name__, "message": str(cleanup_error)}
        result["remaining_clients"] = native.client_details(output)
        if remaining or result["remaining_clients"]:
            result["status"] = "cleanup_required"
        save()


def verify_queued_second_project(client, output, secondary, report):
    project = output / "native/projects" / SECONDARY
    harness.require(secondary is not None and secondary["project"] == SECONDARY
                    and source_manifest(project) == secondary["source_manifest"],
                    "the second project must match its frozen source before queue admission")
    relative_file = "src/Documents/ПроверкаФорм004824/Forms/ФормаДокумента/Module.bsl"
    spec = {"request_id": "queued-peer-" + uuid.uuid4().hex,
            "task": "Inspect the assigned synthetic form module and make its task-local edit.",
            "project_path": str(project), "provider_id": "fixture", "profile": "code",
            "model": "synthetic-tool-model", "allowed_tools": ["read_file", "write_file", "ask_architect"],
            "assignment": harness.versioned_assignment({
                "schema_version": 1, "architecture": "Synthetic second EDT project in the same owned workspace.",
                "configuration": "An independent file base.", "bsp": "No dependency.",
                "rules": "Only the assigned form module is writable.",
                "acceptance_criteria": "The queued work is either executed independently or cancelled before dispatch.",
                "read_files": [relative_file], "write_files": [relative_file], "tests": [],
            }, project),
            "input_files": [relative_file, "worker-context.json"], "max_steps": 6, "timeout_ms": 120000,
            "experiment_arm": "native-main-configuration-queue", "attempt": 1}
    admitted = client.worker({"action": "submit", "specification": spec})
    queued_id = admitted["job_id"]
    try:
        queued = client.worker({"action": "status", "job_id": queued_id})
        harness.require(queued["status"] == "QUEUED" and "started_at" not in queued,
                        "a competing write assignment stays queued in the same EDT")
    finally:
        cancelled = client.worker({"action": "cancel", "job_id": queued_id})
    terminal = client.terminal(queued_id)
    harness.require(cancelled["status"] == terminal["status"] == "CANCELLED"
                    and "started_at" not in terminal
                    and source_manifest(project) == secondary["source_manifest"],
                    "queued cancellation must preserve the second project's sources")
    report["same_workspace_queue"] = {"project": SECONDARY, "admitted": admitted,
                                      "queued": queued, "cancelled": cancelled, "terminal": terminal}


def verify_parallel_delivery(session_file, peer_file, *, allow_client_window):
    files = [session_file, peer_file]
    sessions = [read(path) for path in files]
    for path, session in zip(files, sessions):
        root = path.parent
        harness.require(root.is_relative_to(owned_stand_root()) and path.name == "result.json"
                        and session.get("status") == "running" and Path(session["output"]).resolve() == root,
                        "each overlapping validation requires an owned running workspace")
    harness.require(session_file != peer_file and sessions[0]["pid"] != sessions[1]["pid"]
                    and sessions[0]["mcp_endpoint"] != sessions[1]["mcp_endpoint"]
                    and sessions[0]["archive_sha256"] == sessions[1]["archive_sha256"],
                    "parallel jobs require distinct host and endpoint identities on one package")
    bases = [Path(read(path.parent / "main-configuration-fixture.json")["base"]).resolve(strict=True)
             for path in files]
    harness.require(bases[0] != bases[1] and all(base.is_relative_to(path.parent) for base, path in zip(bases, files)),
                    "each job targets its own physical private base")
    overlap = DeliveryOverlap()
    with ThreadPoolExecutor(max_workers=2) as pool:
        futures = [pool.submit(verify, path, allow_client_window=allow_client_window, overlap=overlap,
                               cancel_leader=index == 0) for index, path in enumerate(files)]
        reports = [future.result() for future in futures]
    lead, peer = reports
    cancellation = next(case for case in lead["cases"] if case["kind"] == "cancel")
    harness.require(lead["status"] == peer["status"] == "passed"
                    and lead["overlap"]["worker_job_id"] != peer["overlap"]["worker_job_id"]
                    and lead["delivered_checkpoint"][MAIN]["target_binding"]
                    != peer["delivered_checkpoint"][MAIN]["target_binding"],
                    "both successful deliveries must have independent worker and base identities")
    harness.require(peer["overlap"]["post_delivery_observed_unix_s"] < cancellation["cancel_observed_unix_s"]
                    <= lead["overlap"]["cancel_settled_unix_s"] <= peer["overlap"]["running_before_release_unix_s"],
                    "the peer must remain running throughout the native cancellation")
    receipt = session_file.parent / "parallel-delivery-acceptance.json"
    result = {"status": "passed", "scope": "owned EDT delivery overlap and cancellation isolation",
              "package_version": sessions[0]["package_version"], "archive_sha256": sessions[0]["archive_sha256"],
              "lanes": [{"session": str(path), "base": str(base),
                         "result": str(path.parent / "main-acceptance/result.json"),
                         "result_sha256": harness.sha(path.parent / "main-acceptance/result.json"),
                         "overlap": report["overlap"]}
                        for path, base, report in zip(files, bases, reports)],
              "cancelled_native_job": cancellation["job_id"],
              "same_workspace_queued_job": lead["same_workspace_queue"]["queued"]["job_id"],
              "receipt": str(receipt)}
    harness.write(receipt, result)
    return result


def verify_parallel_reads(session_file, peer_session_file=None):
    def verified_session(path):
        session = read(path)
        output = Path(session["output"]).resolve(strict=True)
        harness.require(session["status"] == "running" and output.is_relative_to(owned_stand_root())
                        and path == output / "result.json", "a running isolated EDT fixture is required")
        fixture = read(output / "main-configuration-fixture.json")
        harness.require(fixture.get("secondary", {}).get("project") == SECONDARY,
                        "the exact synthetic second project is required")
        _, identity = probe.send(path, "session-identity")
        harness.require(identity.get("passed") is True, "the current probe confirms EDT process and package identity")
        return session, output

    session, output = verified_session(session_file)
    peer, peer_output = verified_session(peer_session_file) if peer_session_file else (session, output)
    if peer_session_file:
        harness.require(output != peer_output and session["pid"] != peer["pid"]
                        and session["mcp_endpoint"] != peer["mcp_endpoint"]
                        and session["archive_sha256"] == peer["archive_sha256"],
                        "two distinct running workspaces on the same package are required")

    record = output / "parallel-reads" / ("attempt-" + uuid.uuid4().hex[:12])
    record.mkdir(parents=True)
    projects = [MAIN, SECONDARY]
    paths = [
        output / "native/projects" / MAIN / MAIN_MODULE,
        peer_output / "native/projects" / SECONDARY / "src/Documents/ПроверкаФорм004824/ПроверкаФорм004824.mdo",
    ]
    arguments = [
        ("bsl_get_method_body", {"projectName": MAIN, "filePath": MAIN_MODULE.removeprefix("src/"), "name": "Сумма"}),
        ("edt_metadata_details", {"projectName": SECONDARY, "objectFqns": ["Document.ПроверкаФорм004824"]}),
    ]
    for path in paths:
        require_unlinked(path)
        harness.require(path.is_file(), "each source must exist before the concurrent request")
    marker = next(line.strip() for line in paths[0].read_text(encoding="utf-8").splitlines()
                  if line.strip().startswith("Возврат Левое "))
    clients = [Client(owner, record / project) for owner, project in zip([session, peer], projects)]
    ready = Barrier(len(clients), timeout=10)
    for client in clients:
        client.initialize("isolated-parallel-reads")
    def semantic_ready(client, tool, request):
        response = client.request("tools/call", {"name": tool, "arguments": request})
        body = response.get("result", {})
        if body.get("isError") and any(code in json.dumps(body) for code in ("PROJECT_NOT_READY", "EDT_NOT_READY")):
            return False
        return harness.unwrap(response)

    for client, (tool, request) in zip(clients, arguments):
        native.wait_until(lambda: semantic_ready(client, tool, request), 120,
                          "the exact project must accept its semantic read before starting the overlap probe")

    def read_project(index):
        project, client, path = projects[index], clients[index], paths[index]
        tool, request = arguments[index]
        before_sha256 = harness.sha(path)
        ready.wait()
        began = time.perf_counter_ns()
        result = client.call(tool, request)
        ended = time.perf_counter_ns()
        if project == MAIN:
            verified = marker in result.get("text", "") and not result.get("has_more")
        else:
            verified = any(node.get("path") == "Document.ПроверкаФорм004824" for node in result.get("nodes", []))
        harness.require(result["projectName"] == project and verified and harness.sha(path) == before_sha256,
                        "each complete read must correspond to the exact unchanged source of its project")
        return {"project": project, "tool": tool, "source_sha256": before_sha256,
                "series_id": client.session["series_id"], "pid": client.session["pid"],
                "started_ns": began, "finished_ns": ended}

    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(read_project, range(len(clients))))
    harness.require(max(item["started_ns"] for item in results) < min(item["finished_ns"] for item in results),
                    "MCP request windows must overlap")
    missing = clients[1].request("tools/call", {"name": arguments[0][0],
                                 "arguments": {**arguments[0][1], "projectName": SECONDARY}})
    harness.require(missing.get("result", {}).get("isError") is True and marker not in json.dumps(missing, ensure_ascii=False),
                    "a module present only in the first project cannot be read through the second project")
    scope = "two concurrent project-scoped semantic reads in " + ("two EDT workspaces" if peer_session_file else "one EDT")
    receipt = {"status": "passed", "scope": scope,
               "series_id": session["series_id"], "pid": session["pid"], "package_version": session["package_version"],
               "archive_sha256": session["archive_sha256"], "reads": results, "foreign_module_refused": True,
               "receipt": str(record / "result.json")}
    harness.write(record / "result.json", receipt)
    return receipt


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["prepare", "launch", "verify", "verify-reads", "verify-parallel-delivery"])
    parser.add_argument("--profile", type=Path)
    parser.add_argument("--session", type=Path)
    parser.add_argument("--peer-session", type=Path, help="Second independent workspace for the overlap checks")
    parser.add_argument("--allow-client-window", action="store_true")
    parser.add_argument("--verify-mcp-deadline", action="store_true",
                        help="Also complete the existing 120-second test through the real MCP host")
    args = parser.parse_args()
    if args.peer_session and args.action not in {"verify-reads", "verify-parallel-delivery"}:
        parser.error("--peer-session is supported only for overlap checks")
    if args.action == "verify-parallel-delivery" and not args.peer_session:
        parser.error("verify-parallel-delivery requires --peer-session")
    if args.action == "prepare":
        if args.profile is None:
            parser.error("prepare requires --profile")
        result = prepare(args.profile.resolve(strict=True))
    else:
        if args.session is None:
            parser.error("launch and verification require --session")
        if args.action == "launch":
            result = launcher.launch(read(args.session))
        elif args.action == "verify-reads":
            peer = args.peer_session.resolve(strict=True) if args.peer_session else None
            result = verify_parallel_reads(args.session.resolve(strict=True), peer)
        elif args.action == "verify-parallel-delivery":
            result = verify_parallel_delivery(args.session.resolve(strict=True), args.peer_session.resolve(strict=True),
                                              allow_client_window=args.allow_client_window)
        else:
            result = verify(args.session.resolve(strict=True), allow_client_window=args.allow_client_window,
                            verify_mcp_deadline=args.verify_mcp_deadline)
    print(json.dumps({"status": result["status"], "scope": result.get("scope", result.get("verification_scope")),
                      **({"receipt": result["receipt"]} if "receipt" in result else {})}, ensure_ascii=False))
    return 0 if result["status"] in {"prepared", "passed", "closed"} else 1


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    raise SystemExit(main())

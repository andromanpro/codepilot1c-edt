"""Qualify Windows GSD and frozen BSP knowledge through the normal isolated EDT MCP host."""

import argparse
import hashlib
import importlib.util
import json
from pathlib import Path
import sys
import time
import uuid
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("native_context_shared", ROOT / "run-worker-acceptance.py")
shared = importlib.util.module_from_spec(spec)
spec.loader.exec_module(shared)


def verify_managed_source(worker, request, terminal, output, profile):
    native = shared.load("native_context_yaxunit", ROOT / "run-worker-yaxunit-acceptance.py")
    binding = native.verify(worker, request, terminal, output, profile, connection_only=True)
    project = "WorkerAcceptanceTests"
    relative = "src/CommonModules/Тесты_Оснастка/Module.bsl"
    target = output / "projects" / project / relative
    original = target.read_bytes()
    result = {"status": "running", "scope": "Public managed source checkpoint on a real EDT extension",
              "binding": binding, "phases": [], "paid_model_requests": 0}
    report = output / "native-managed-source.json"

    def call(name, arguments):
        return shared.unwrap(request("tools/call", {"name": name, "arguments": arguments}))

    def observe(phase, expected=None):
        deadline = time.monotonic() + 60
        attempts = []
        while True:
            state = call("edt_infobase_state", {"project": project, "delivery_identity": True,
                                                "source_receipt": True})
            attempts.append(state)
            receipt = state.get("source_receipt", {})
            identity = receipt.get("source_identity", {})
            valid = receipt.get("complete") is True and state.get("source_snapshot_stable") is True
            if valid and (expected is None or expected(identity.get("sha256"))):
                shared.require(identity.get("format") == "source-edt-sha256-v1", "default native source format")
                shared.require(state["source_observation_strategy"] == "native_bracketed_single_content_capture",
                               "default native observation strategy")
                metrics = state["source_capture_metrics"]
                shared.require(len(metrics) == 1 and metrics[0].get("strategy") == "edt_managed"
                               and metrics[0].get("full_tree_scans") == 0, "managed source has no full filesystem scan")
                result["phases"].append({"name": phase, "attempts": attempts})
                shared.write(report, result)
                return identity["sha256"]
            if time.monotonic() >= deadline:
                result["phases"].append({"name": phase, "attempts": attempts})
                shared.write(report, result)
                raise TimeoutError("Managed source checkpoint did not settle for " + phase)
            time.sleep(0.5)

    try:
        baseline = observe("baseline")
        observe("repeated", lambda digest: digest == baseline)
        changed = original.decode("utf-8-sig") + "\n// Native managed-source fixture " + uuid.uuid4().hex + "\n"
        call("write_file", {"path": project + "/" + relative, "content": changed, "overwrite": True})
        shared.require(target.read_text(encoding="utf-8-sig") == changed, "native edit written to the assigned module")
        native_digest = observe("native_edit", lambda digest: digest != baseline)
        observe("native_edit_repeated", lambda digest: digest == native_digest)
        external = changed + "// Controlled external refresh fixture\n"
        target.write_text(external, encoding="utf-8")
        call("list_files", {"path": project + "/src/CommonModules/Тесты_Оснастка", "recursive": True})
        observe("external_edit_after_refresh", lambda digest: digest != native_digest)
        result["status"] = "passed"
    except BaseException as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        try:
            call("write_file", {"path": project + "/" + relative,
                                "content": original.decode("utf-8-sig"), "overwrite": True})
            # The native text writer preserves content. Restore an original BOM only when present.
            if target.read_bytes() != original:
                target.write_bytes(original)
                call("list_files", {"path": project + "/src/CommonModules/Тесты_Оснастка", "recursive": True})
            result["restored_exact_bytes"] = target.read_bytes() == original
            if result["status"] == "passed":
                observe("restored", lambda digest: digest == baseline)
        except BaseException as failure:
            result.update(status="failed", cleanup_error={"type": type(failure).__name__, "message": str(failure)})
            raise
        finally:
            shared.write(report, result)
    return result


def verify_adoption(worker, request, terminal, output, profile):
    def call(name, arguments):
        return shared.unwrap(request("tools/call", {"name": name, "arguments": arguments}))

    native = shared.load("native_adoption_setup", ROOT / "run-worker-yaxunit-acceptance.py")
    if not profile.get("verify_managed_source", False):
        native.verify(worker, request, terminal, output, profile, connection_only=True)
    index = call("scan_metadata_index", {"projectName": "CpUpgradeForms", "scope": "all", "limit": 100})
    collections = {"Catalog": "Catalogs", "Document": "Documents", "DataProcessor": "DataProcessors", "CommonModule": "CommonModules"}
    candidates = [item["fqn"] for item in index["items"] if item["fqn"].split(".")[0] in collections]
    shared.require(bool(candidates), "synthetic parent has a real supported object for adoption")
    fqn = candidates[0]
    shared.require(len(fqn.split(".")) == 2, "canonical native object identity")
    kind = fqn.split(".")[0]
    name = fqn.split(".")[1]
    project = output / "projects/WorkerAcceptanceTests"
    parent = output / "projects/CpUpgradeForms"
    module = "src/CommonModules/Тесты_Оснастка/Module.bsl"
    root_file = "src/Configuration/Configuration.mdo"
    adopted_file = "src/" + collections[kind] + "/" + name + "/" + name + ".mdo"
    outputs = [root_file, adopted_file]
    if kind == "CommonModule":
        outputs.append("src/CommonModules/" + name + "/Module.bsl")
    shared.require(not (project / adopted_file).exists(), "native fixture begins without the adopted object")
    parent_before = {str(path.relative_to(parent)): shared.sha(path) for path in parent.rglob("*") if path.is_file()}
    assignment = {"schema_version": 1, "architecture": "Adopt exactly the assigned existing parent object and check its synonym property.",
                  "configuration": "Synthetic CpUpgradeForms parent and WorkerAcceptanceTests extension.",
                  "bsp": "BSP is absent from this synthetic native adoption fixture.",
                  "rules": "Use only the assigned semantic extension operations and preserve the parent.",
                  "acceptance_criteria": "The adopted object is independently visible in the extension and the parent sources are unchanged.",
                  "read_files": [module, root_file], "write_files": outputs, "tests": [],
                  "metadata_objects": [fqn], "metadata_outputs": {fqn: outputs},
                  "parent_project": {"project_path": str(parent), "read_files": []}}
    assignment = shared.versioned_assignment(assignment, project)
    specification = {"request_id": "adoption-native-" + uuid.uuid4().hex, "task": "ADOPT_NATIVE_FIXTURE|" + fqn,
                     "project_path": str(project), "profile": "code", "provider_id": "fixture", "model": "synthetic-tool-model",
                     "assignment": assignment, "allowed_tools": ["extension_manage", "edt_validate_request", "ask_architect"],
                     "input_files": [module, root_file, "worker-context.json"], "max_steps": 6,
                     "timeout_ms": 60000, "experiment_arm": "native-adoption-correctness", "attempt": 1}
    result = {"status": "running", "scope": "Normal native worker adoption and property state mutation",
              "index": index, "fqn": fqn, "specification": specification, "paid_model_requests": 0}
    report = output / "native-adoption.json"
    shared.write(report, result)
    submitted = worker({"action": "submit", "specification": specification})
    outcome = terminal(submitted["job_id"])
    result["worker_job"] = outcome
    if outcome["status"] != "COMPLETED":
        result["status"] = "failed"
    shared.write(report, result)
    shared.require(outcome["status"] == "COMPLETED", "assigned native adoption worker completed")
    reread = call("extension_manage", {"command": "list_objects", "extension_project": "WorkerAcceptanceTests", "limit": 100})
    shared.require(any(item.get("fqn") == fqn for item in reread["items"]), "adopted object independently visible in the native model")
    shared.require((project / adopted_file).is_file(), "adopted metadata artifact materialized")
    state = ET.parse(project / adopted_file).getroot().findtext("extension/synonym")
    shared.require(state == "Checked", "native synonym property state independently persisted")
    parent_after = {str(path.relative_to(parent)): shared.sha(path) for path in parent.rglob("*") if path.is_file()}
    shared.require(parent_before == parent_after, "native worker adoption preserves every parent file")
    result.update(status="passed", native_objects=reread, parent_unchanged=True, synonym_state=state,
                  adopted_artifact_sha256=shared.sha(project / adopted_file))
    shared.write(report, result)
    result["audit"] = worker({"action": "audit", "job_id": submitted["job_id"], "audit": {
        "verdict": "accepted", "artifact_sha256": shared.sha(report), "elapsed_ms": 0, "state_verified": True}})
    shared.write(report, result)
    return result


def verify_dcs(worker, request, terminal, output):
    adopted = json.loads((output / "native-adoption.json").read_text(encoding="utf-8"))
    owner = adopted["fqn"]
    project = output / "projects/WorkerAcceptanceTests"
    owner_file = adopted["specification"]["assignment"]["write_files"][1]
    template = str(Path(owner_file).parent / "Templates/NativeWorkerSchema/Template.dcs").replace("\\", "/")
    shared.require(not (project / template).exists(), "native DCS fixture starts without the assigned schema")
    assignment = {"schema_version": 1, "architecture": "Create only the assigned schema, one query dataset, one parameter and one calculated field.",
                  "configuration": "Synthetic WorkerAcceptanceTests extension with one adopted native owner.",
                  "bsp": "BSP is absent from this schema transport fixture.",
                  "rules": "Use assigned DCS tools and validation tokens. Preserve parent sources and object identity.",
                  "acceptance_criteria": "Independent native summary and persisted platform XML expose all assigned schema nodes.",
                  "read_files": [owner_file], "write_files": [owner_file, template], "tests": [],
                  "metadata_objects": [owner], "metadata_outputs": {owner: [owner_file, template]}}
    assignment = shared.versioned_assignment(assignment, project)
    specification = {"request_id": "dcs-native-" + uuid.uuid4().hex,
                     "task": "DCS_NATIVE_FIXTURE|WorkerAcceptanceTests|" + owner, "project_path": str(project),
                     "profile": "code", "provider_id": "fixture", "model": "synthetic-tool-model", "assignment": assignment,
                     "allowed_tools": ["dcs_manage", "edt_validate_request", "ask_architect"],
                     "input_files": [owner_file, "worker-context.json"], "max_steps": 12, "timeout_ms": 90000,
                     "experiment_arm": "native-dcs-correctness", "attempt": 1}
    result = {"status": "running", "scope": "Native worker DCS mutations and persisted platform schema",
              "specification": specification, "paid_model_requests": 0}
    report = output / "native-dcs.json"
    shared.write(report, result)
    try:
        job = worker({"action": "submit", "specification": specification})["job_id"]
        result["worker_job"] = terminal(job)
        shared.write(report, result)
        shared.require(result["worker_job"]["status"] == "COMPLETED", "native DCS worker completed")
        summary = shared.unwrap(request("tools/call", {"name": "dcs_manage", "arguments": {
            "command": "get_summary", "project": "WorkerAcceptanceTests", "owner_fqn": owner}}))
        shared.require(summary["schemaPresent"] is True and summary["dataSetsCount"] == 1
                       and summary["parametersCount"] == 1 and summary["calculatedFieldsCount"] == 1,
                       "independent native summary exposes one node of each assigned kind")
        xml = ET.parse(project / template).getroot()
        namespace = "{http://v8.1c.ru/8.1/data-composition-system/schema}"
        shared.require(xml.tag == namespace + "DataCompositionSchema", "native DCS uses the platform schema namespace")
        for name in ["dataSet", "parameter", "calculatedField"]:
            shared.require(len(xml.findall(namespace + name)) == 1, "persisted native DCS node count for " + name)
        result.update(status="passed", summary=summary, schema_path=str(project / template), schema_sha256=shared.sha(project / template),
                      platform_xdto_execution="pending_separate_platform_verification")
        shared.write(report, result)
        result["audit"] = worker({"action": "audit", "job_id": job, "audit": {
            "verdict": "accepted", "artifact_sha256": shared.sha(report), "elapsed_ms": 0, "state_verified": True}})
        return result
    except BaseException as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        shared.write(report, result)


def verify_method_batch(worker, request, terminal, output, profile):
    native = shared.load("native_method_batch_setup", ROOT / "run-worker-yaxunit-acceptance.py")
    if not profile.get("verify_managed_source", False) and not profile.get("verify_adoption", False):
        native.verify(worker, request, terminal, output, profile, connection_only=True)
    project = "WorkerAcceptanceTests"
    relative = "CommonModules/Тесты_Оснастка/Module.bsl"
    source = output / "projects" / project / "src" / relative
    before = shared.sha(source)
    report = output / "native-method-batch.json"
    result = {"status": "running", "scope": "Native semantic batch correctness; no comparative speed claim",
              "source_sha256_before": before, "paid_model_requests": 0}
    shared.write(report, result)

    def call(name, arguments):
        return shared.unwrap(request("tools/call", {"name": name, "arguments": arguments}))

    arguments = {"projectName": project, "filePath": relative}
    try:
        listing = call("bsl_list_methods", {**arguments, "limit": 2})
        names = [item["name"] for item in listing["items"]]
        shared.require(len(names) == 2 and len(set(names)) == 2, "two distinct native methods available")
        singles = [call("bsl_get_method_body", {**arguments, "name": name}) for name in names]
        missing = "MissingBatchFixture" + uuid.uuid4().hex
        batch = call("bsl_get_method_body", {**arguments, "names": [names[0], missing, names[1]]})
        result.update(listing=listing, single_results=singles, batch_result=batch)
        shared.write(report, result)
        shared.require([entry["name"] for entry in batch["methods"]] == [names[0], missing, names[1]],
                       "batch preserves requested order including the missing method")
        shared.require(batch["methods"][0]["result"] == singles[0]
                       and batch["methods"][2]["result"] == singles[1],
                       "native batch bodies and coordinates match separate semantic reads")
        shared.require(batch["methods"][1]["error"]["code"] == "METHOD_NOT_FOUND",
                       "missing method has its own explicit result")
        rejected = request("tools/call", {"name": "bsl_get_method_body", "arguments": {
            **arguments, "name": names[0], "names": names}})
        result["conflicting_arguments_response"] = rejected
        shared.require(rejected.get("result", {}).get("isError") is True, "conflicting name and names rejected")
        result["status"] = "passed"
    except BaseException as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        result["source_sha256_after"] = shared.sha(source)
        result["source_preserved"] = result["source_sha256_after"] == before
        if not result["source_preserved"]:
            result["status"] = "failed"
        shared.write(report, result)
        shared.require(result["source_preserved"], "native method read preserves source bytes")
    return result


def verify_form_services(call, request, output, project_name, form_fqn):
    _, document, _, form = form_fqn.split(".")
    form_dir = output / "projects" / project_name / "src/Documents" / document / "Forms" / form
    form_source = form_dir / "Form.form"
    module = form_dir / "Module.bsl"
    target = {"project": project_name, "form_fqn": form_fqn}
    native = shared.load("native_form_wait", ROOT / "run-worker-yaxunit-acceptance.py")

    def inspect():
        try:
            return call("inspect_form_layout", {**target, "include_properties": True})
        except RuntimeError:
            return None

    baseline = native.wait_until(inspect, 75, "Synthetic form never became readable in EDT")
    commands_before = [item.findtext("name") for item in ET.parse(form_source).findall("formCommands")]
    shared.require("Пересчитать" in commands_before, "expected synthetic form identity")

    def mutate(operations, allow_error=False):
        payload = {**target, "operations": operations}
        checked = call("edt_validate_request", {"project": project_name, "operation": "mutate_form_model",
                                                "payload": payload})
        token = checked.get("validation_token") or checked["validationToken"]
        arguments = {**payload, "validation_token": token}
        if not allow_error:
            return call("mutate_form_model", arguments)
        failure = request("tools/call", {"name": "mutate_form_model", "arguments": arguments})["result"]
        message = " ".join(part.get("text", "") for part in failure.get("content", []))
        shared.require(failure.get("isError") is True and "METADATA_ALREADY_EXISTS" in message,
                       "duplicate native command has a specific refusal")
        return failure

    handler = "ПриОткрытииПроверкаСервиса"
    command = "ПробаСозданияКоманды"
    group = "ПробаСервисаГруппы"
    button = "ПробаСервисаКнопки"
    alias = "ПовторноеДействие"
    handler_result = mutate([{"op": "set_event_handler", "target": "form", "event": "OnOpen", "handler_name": handler}])
    handler_map = {item.findtext("event"): item.findtext("name") for item in ET.parse(form_source).findall("handlers")}
    shared.require(handler_map.get("OnOpen") == handler and "Процедура " + handler + "(" in module.read_text("utf-8-sig"),
                   "native form event and its BSL stub persisted")
    creation_result = mutate([{"op": "add_command", "name": command},
                              {"op": "add_group", "name": group, "group_type": "USUAL_GROUP"},
                              {"op": "add_button", "name": button, "command_name": command,
                               "parent_item_name": group}])
    saved = ET.parse(form_source)
    commands_after = [item.findtext("name") for item in saved.findall("formCommands")]
    group_item = next(item for item in saved.findall("items") if item.findtext("name") == group)
    button_item = next(item for item in group_item.findall("items") if item.findtext("name") == button)
    shared.require(commands_after == commands_before + [command]
                   and button_item.findtext("commandName") == "Form.Command." + command
                   and creation_result["handler_stubs_written"] == [command]
                   and "Процедура " + command + "(" in module.read_text("utf-8-sig"),
                   "native group, bound button, and exactly one command stub persisted together")
    original_module = shared.sha(module)
    reuse_result = mutate([{"op": "add_command", "name": alias, "action": "Пересчитать"}])
    command_items = ET.parse(form_source).findall("formCommands")
    alias_command = next(item for item in command_items if item.findtext("name") == alias)
    shared.require(alias_command.findtext("action/handler/name") == "Пересчитать"
                   and reuse_result["handler_stubs_skipped_existing"] == ["Пересчитать"]
                   and shared.sha(module) == original_module,
                   "native command reuses its existing BSL handler without rewriting the module")
    before_rejection = [shared.sha(path) for path in (form_source, module)]
    rejection = mutate([{"op": "add_command", "name": command}], allow_error=True)
    shared.require([shared.sha(path) for path in (form_source, module)] == before_rejection,
                   "duplicate native command leaves the form and module unchanged")
    return {"form": form_fqn, "baseline": baseline, "handler": handler_result, "creation": creation_result,
            "reuse": reuse_result, "reuse_preserves_module": True,
            "duplicate": rejection, "preserved_after_rejection": True, "source_sha256": before_rejection}


def verify(worker, request, terminal, output, profile):
    project = output / "projects" / profile["project_name"]
    results = {"scope": "Native GSD persistence and one frozen knowledge read on a synthetic Eclipse project",
               "actual_bsp_api_execution": False, "paid_model_requests": 0}
    entries = {}

    if profile.get("verify_provider_surface", False):
        legacy = request("tools/list", {"profile": "legacy"})["result"]["tools"]
        definitions = {tool["name"]: tool["inputSchema"] for tool in legacy}
        shared.require(len(definitions) == len(legacy), "one schema per legacy tool")
        shared.require("dcs_upsert_border_appearance" in definitions["edt_validate_request"]
                       ["properties"]["operation"]["enum"], "native schema advertises border validation")
        shared.require(definitions["read_file"]["properties"]["source"]["enum"] == ["saved", "current"],
                       "native schema advertises saved and current editor reads")
        shared.require(definitions["write_file"]["properties"]["overwrite"]["enum"] == [True],
                       "native schema preserves the overwrite constraint")
        for name in ("read_file", "write_file", "edit_file", "edt_validate_request"):
            contract = shared.unwrap(request("tools/call", {"name": "edt.help", "arguments": {
                "args": {"action": "contract", "op": name}}}))
            shared.require(contract["op"] == name, "compact contract names the exact legacy operation")
        catalog = output / "provider-schemas.json"
        shared.write(catalog, definitions)
        results["provider_surface"] = {"legacy_count": len(legacy), "catalog": str(catalog),
                                       "catalog_sha256": shared.sha(catalog)}

    def call(name, arguments, allow_error=False):
        if name not in entries:
            contract = shared.unwrap(request("tools/call", {"name": "edt.help", "arguments": {
                "args": {"action": "contract", "op": name}}}))
            shared.require(contract["op"] == name, "compact operation identity")
            entries[name] = contract["entry"]
        response = request("tools/call", {"name": entries[name], "arguments": {"op": name, "args": arguments}})
        if allow_error:
            shared.require(response.get("result", {}).get("isError") is True, "negative native call rejected")
        return shared.unwrap(response, allow_error=allow_error)

    if profile.get("verify_nested_ui_arguments", False):
        start = {"action": "start", "project": profile["project_name"], "base_uuid": str(uuid.uuid4()),
                 "idempotency_key": "invalid-nested-navigation", "driver": "testpilot"}
        opening = {"action": "open", "expected_form": "SchemaFixture", "expect": {"form": "SchemaFixture"}}
        contract = shared.unwrap(request("tools/call", {"name": "edt.help", "arguments": {
            "args": {"action": "contract", "op": "edt_ui_run"}}}))
        receipts = output / "workspace/.metadata/.plugins/com.codepilot1c.core/ui-runs"
        before = set(receipts.glob("ui-*.json"))
        rejections = {}
        for name, variant in (("neither", {}), ("both", {"navigation_link": "e1cib/list/Document.SchemaFixture",
                                                        "navigation_from": "SavedDocument"})):
            arguments = {**start, "steps": [{**opening, **variant}]}
            routes = {"legacy": {"name": "edt_ui_run", "arguments": arguments},
                      "compact": {"name": contract["entry"], "arguments": {"op": "edt_ui_run", "args": arguments}}}
            for route, invocation in routes.items():
                failure = request("tools/call", invocation)["result"]
                message = " ".join(part.get("text", "") for part in failure.get("content", []))
                shared.require(failure.get("isError") is True and "Choose navigation_link or navigation_from" in message,
                               "both tool surfaces reject the same invalid nested TestPilot navigation before starting")
                rejections[name + "_" + route] = failure
        shared.require(set(receipts.glob("ui-*.json")) == before, "no UI run was admitted")
        results["nested_ui_arguments"] = rejections

    if profile.get("verify_form_services"):
        results["form_services"] = verify_form_services(call, request, output, "CpUpgradeForms",
                                                       profile["verify_form_services"])

    if profile.get("verify_qa_plan", False):
        plan = call("qa_plan_scenario", {
            "goal": "Проверить создание документа поступления",
            "recipe_id": "create_document_draft",
            "project_name": profile["project_name"],
            "object_name": "ПоступлениеТоваров",
            "object_type": "Document",
            "section_name": "Поступление товаров",
            "table_name": "Товары",
            "close_current_window": True,
        })
        shared.require(plan["status"] == "planned" and any(step["intent"] == "client.close_named"
                       for step in plan["plan"]["steps"]), "native QA uses the packaged step registry")
        results["qa_plan"] = plan

    router = call("skill", {"name": "bsp", "resource": "SKILL.md", "start_line": 1, "line_count": 25})
    bundled = ROOT.parent / "bundles/com.codepilot1c.core/skills/bsp"
    router_hash = hashlib.sha256((bundled / "SKILL.md").read_bytes()).hexdigest()
    shared.require(router["sha256"] == router_hash, "native bundled BSP resource identity")
    shared.require(router["name"] == "bsp" and router["resource"] == "SKILL.md", "native skill routing")
    omit_resource = profile.get("verify_frozen_bsp_default") is True
    assigned_resource = "references/print-reports.md" if omit_resource else "SKILL.md"
    expected = hashlib.sha256((bundled / assigned_resource).read_bytes()).hexdigest()
    assignment = {"schema_version": 1, "architecture": "Read the assigned immutable reference only.",
                  "configuration": "Synthetic Eclipse project, no applied BSP implementation.",
                  "bsp": "BSP reference material is available for learning. The fixture has no BSP API implementation.",
                  "rules": "Use only assigned skill material and ask about contradictions.",
                  "acceptance_criteria": "Read exactly the assigned BSP resource and retain its SHA witness.",
                  "read_files": [profile["input_file"]], "write_files": [], "tests": [],
                  "knowledge": [{"name": "bsp", "resource": assigned_resource, "sha256": expected}]}
    assignment = shared.versioned_assignment(assignment, project)
    specification = {"request_id": "knowledge-native-" + uuid.uuid4().hex,
                     "task": "READ_KNOWLEDGE_FIXTURE|bsp|" + ("" if omit_resource else assigned_resource),
                     "project_path": str(project),
                     "profile": "explore", "provider_id": "fixture", "model": "synthetic-tool-model",
                     "assignment": assignment, "allowed_tools": ["skill", "ask_architect"],
                     "input_files": [profile["input_file"], "worker-context.json"], "max_steps": 4,
                     "timeout_ms": 30000, "experiment_arm": "native-context-correctness", "attempt": 1}
    submitted = worker({"action": "submit", "specification": specification})
    outcome = terminal(submitted["job_id"])
    shared.require(outcome["status"] == "COMPLETED", "normal worker knowledge assignment completed")
    verification = outcome["result"]["verification"] if "result" in outcome else outcome["verification"]
    reads = verification["knowledge_reads"]
    shared.require(len(reads) == 1 and reads[0]["sha256"] == expected and reads[0]["resource"] == assigned_resource,
                   "frozen skill actual read recorded")
    results["bsp"] = {"resource": router, "worker_job": outcome, "read_receipts": reads,
                      "worker_resource_argument_omitted": omit_resource}

    initial = call("gsd_get_state", {"project_path": str(project)})
    target = str(project)
    workspace_alias = None
    rejected_alias = None
    if profile.get("verify_windows_workspace_alias", False):
        workspace_alias = "/workspace/" + profile["project_name"]
        shared.require(call("gsd_get_state", {"project_path": workspace_alias}) == initial,
                       "workspace alias identifies the same native GSD project")
        rejected_alias = request("tools/call", {"name": entries["gsd_get_state"], "arguments": {
            "op": "gsd_get_state", "args": {"project_path": workspace_alias + "-unregistered"}}})
        shared.require(rejected_alias.get("result", {}).get("isError") is True,
                       "unregistered workspace alias is rejected")
        target = workspace_alias
    outside = project.parent
    denied = request("tools/call", {"name": entries["gsd_get_state"], "arguments": {
        "op": "gsd_get_state", "args": {"project_path": str(outside)}}})
    shared.require(denied.get("result", {}).get("isError") is True, "GSD rejects an unregistered parent directory")
    shared.require(not (outside / ".codepilot1c").exists(), "unregistered GSD target remains untouched")

    def identity(state):
        return {"project_path": target, "expected_cycle_id": state["cycle_id"],
                "expected_generation": state["generation"], "expected_revision": state["revision"]}

    transition = call("gsd_transition", {**identity(initial), "target_phase": "PLANNING"})
    planning = call("gsd_get_state", {"project_path": str(project)})
    shared.require(planning["phase"] == "PLANNING" and planning["revision"] > initial["revision"],
                   "native Windows GSD transition read back")
    plan_arguments = {**identity(planning), "goal": "Qualify the native Windows GSD store.",
                      "acceptance_criteria": [{"id": "native-state", "description": "Read back the persisted native plan.", "required": True}],
                      "tasks": [{"id": "native-read", "title": "Read the persisted plan", "execution_kind": "READ_ONLY",
                                 "wave_id": "native-wave", "depends_on": []}],
                      "waves": [{"id": "native-wave", "name": "Native persistence", "task_ids": ["native-read"]}]}
    created = call("gsd_create_plan", plan_arguments)
    persisted = call("gsd_get_state", {"project_path": str(project)})
    shared.require(persisted["goal"] == plan_arguments["goal"] and len(persisted["tasks"]) == 1,
                   "native GSD plan persisted and independently read")
    rejected = call("gsd_create_plan", {**plan_arguments, "goal": "Stale update must be rejected"}, allow_error=True)
    preserved = call("gsd_get_state", {"project_path": str(project)})
    shared.require(preserved == persisted, "stale native GSD mutation leaves the original plan intact")
    results["gsd"] = {"initial": initial, "transition": transition, "planning": planning,
                      "creation": created, "persisted": persisted, "stale_rejection": rejected, "preserved": preserved,
                      "unregistered_target_rejection": denied, "workspace_alias_verified": workspace_alias,
                      "unregistered_alias_rejection": rejected_alias}
    if profile.get("verify_managed_source", False):
        results["managed_source"] = verify_managed_source(worker, request, terminal, output, profile)
    if profile.get("verify_adoption", False):
        results["adoption"] = verify_adoption(worker, request, terminal, output, profile)
    if profile.get("verify_dcs", False):
        results["dcs"] = verify_dcs(worker, request, terminal, output)
    if profile.get("verify_method_batch", False):
        results["method_batch"] = verify_method_batch(worker, request, terminal, output, profile)
    results["status"] = "passed"
    shared.write(output / "native-context.json", results)
    return results


def verify_gui_context(profile, output):
    """Exercise the actual MCP tools against one owned unsaved native BSL editor."""
    session_file = Path(profile["gui_session"]).resolve(strict=True)
    session = json.loads(session_file.read_text(encoding="utf-8"))
    stand = Path(session["output"]).resolve(strict=True)
    shared.require(session["status"] == "running" and output.is_relative_to(stand), "owned running GUI session")
    output.mkdir(parents=True, exist_ok=False)
    probe = shared.load("context_gui_probe", Path(profile["probe_helper"]))
    http = shared.load("context_gui_http", Path(profile["http_helper"]))
    endpoint = session["mcp_endpoint"]
    authorization = "Bearer " + (stand / "security/bearer-token").read_text(encoding="ascii").strip()
    sequence = 0
    mcp_session = None
    result = {"status": "running", "scope": "Native R1-01 correctness and tool payload sizes",
              "paid_model_requests": 0, "calls": [], "package_version": session["package_version"]}
    report = output / "result.json"

    def request(method, arguments):
        nonlocal sequence, mcp_session
        sequence += 1
        payload = {"jsonrpc": "2.0", "id": sequence, "method": method, "params": arguments}
        started = time.perf_counter_ns()
        response, updated = http._post(endpoint, payload, authorization, 60, mcp_session)
        mcp_session = updated or mcp_session
        file = output / (f"rpc-{sequence:03d}.json")
        shared.write(file, {"request": payload, "response": response})
        result["calls"].append({"method": method, "tool": arguments.get("name"),
                                "elapsed_ms": (time.perf_counter_ns() - started) / 1_000_000,
                                "response_bytes": len(json.dumps(response, ensure_ascii=False).encode("utf-8")),
                                "tool_text_bytes": sum(len(part.get("text", "").encode("utf-8"))
                                                       for part in response.get("result", {}).get("content", [])
                                                       if part.get("type") == "text"),
                                "primary": str(file), "sha256": shared.sha(file)})
        shared.write(report, result)
        return response

    def call(name, arguments, allow_error=False):
        return shared.unwrap(request("tools/call", {"name": name, "arguments": arguments}), allow_error=allow_error)

    def text(value):
        if isinstance(value.get("data"), str):
            return value["data"]
        return "\n".join(part.get("text", "") for part in value.get("content", []) if part.get("type") == "text")

    fixture = None
    try:
        native = shared.load("context_gui_native_wait", ROOT / "run-worker-yaxunit-acceptance.py")
        native.wait_until(lambda: not shared.port_free(int(endpoint.split(":")[2].split("/")[0])), 120,
                          "private GUI MCP listener")
        shared.unwrap(request("initialize", {"protocolVersion": "2025-03-26", "capabilities": {},
                                               "clientInfo": {"name": "native-context-acceptance", "version": "1"}}))
        http._post(endpoint, {"jsonrpc": "2.0", "method": "notifications/initialized"}, authorization, 30, mcp_session)
        def ready():
            opener = native.urllib.request.build_opener(native.urllib.request.ProxyHandler({}))
            try:
                response = opener.open(endpoint.removesuffix("/mcp") + "/health/ready", timeout=30)
            except native.urllib.error.HTTPError as pending:
                response = pending
            with response:
                readiness = json.loads(response.read())
            shared.write(output / "readiness.json", readiness)
            return any(item.get("name") == "CpUpgradeForms" and item.get("state") == "ready"
                       for item in readiness.get("projects", []))
        native.wait_until(ready, 120, "native current-source project ready")
        probe_file, opened = probe.send(session_file, "context-source-open", timeout=120,
                                        parameters={"diagnostic_count": profile.get("diagnostic_count", 3)})
        shared.require(opened.get("passed") is True, "owned native BSL editor opened and changed")
        fixture = opened["context_source"]
        result["editor_fixture"] = {**fixture, "primary": str(probe_file)}
        source = stand / "projects" / fixture["project"] / Path(fixture["path"]).relative_to("/" + fixture["project"])
        saved = text(call("read_file", {"path": fixture["path"], "start_line": 1, "end_line": 500}))
        current = text(call("read_file", {"path": fixture["path"], "source": "current", "start_line": 1, "end_line": 500}))
        shared.require(fixture["sentinel"] not in saved and fixture["sentinel"] in current,
                       "current source contains the unsaved native editor text")
        shared.require("**Editor dirty:** true" in current and "**Document stamp:**" in current,
                       "current source identifies its unsaved revision")
        search = {"projectName": fixture["project"], "query": fixture["sentinel"], "scope": "modules",
                  "compact": True, "max_results": 5}
        stored = call("edt_search_in_code", {**search, "source": "saved"})
        live = call("edt_search_in_code", {**search, "source": "current"})
        shared.require(stored["results"] == [] and len(live["results"]) == 1,
                       "compact search uses the captured live editor instead of stored source")
        shared.require(live["results"][0]["editor_dirty"] is True
                       and fixture["sentinel"] in live["results"][0]["text"], "exact current matching line")
        same_query = {"projectName": fixture["project"], "query": "Процедура", "scope": "modules"}
        detailed_search = call("edt_search_in_code", same_query)
        detailed_size = result["calls"][-1]["tool_text_bytes"]
        exact_search = call("edt_search_in_code", {**same_query, "compact": True})
        shared.require(not exact_search["has_more"] and len(detailed_search["results"]) == len(exact_search["results"]),
                       "same finite search corpus is returned in both formats")
        for full, compact in zip(detailed_search["results"], exact_search["results"]):
            shared.require(all(full[key] == compact[key] for key in ["file_path", "line", "column"])
                           and full["snippet"] == compact["text"].strip(), "compact search preserves exact locations and text")
        result["search_payload_control"] = {"query": same_query, "matches": len(exact_search["results"]),
                                            "detailed_tool_text_bytes": detailed_size,
                                            "compact_tool_text_bytes": result["calls"][-1]["tool_text_bytes"],
                                            "scope": "correctness payload control, comparative speed series deferred"}
        diagnostics = {"scope": "file", "path": fixture["path"], "project_name": fixture["project"],
                       "severity": "error", "include_runtime_markers": False, "format": "summary",
                       "group_by": "check", "max_groups": 1, "max_items": 1,
                       "check_ids": [fixture["diagnostic_check"]]}
        summary = call("get_diagnostics", diagnostics)
        shared.require(summary["editor_dirty"] is True, "file diagnostics identify the actual unsaved editor")
        shared.require(summary["filtered_total"] == fixture["diagnostic_count"]
                       and summary["errors"] == fixture["diagnostic_count"], "real diagnostic counts precede output limits")
        shared.require(summary["groups"][0]["examples_truncated"] is True, "limited native examples explicitly reported")
        summary_size = result["calls"][-1]["tool_text_bytes"]
        detailed_diagnostics = text(call("get_diagnostics", {"scope": "file", "path": fixture["path"],
                                   "project_name": fixture["project"], "severity": "error", "include_runtime_markers": False}))
        shared.require(all(fixture["sentinel"] + " diagnostic " + str(index) in detailed_diagnostics
                           for index in range(fixture["diagnostic_count"])), "detailed control contains every fixture diagnostic")
        result["diagnostic_payload_control"] = {"detailed_tool_text_bytes": result["calls"][-1]["tool_text_bytes"],
                                                "summary_tool_text_bytes": summary_size, "diagnostics": summary["filtered_total"]}
        group_results = {}
        for group in ["module", "object"]:
            grouped = call("get_diagnostics", {**diagnostics, "group_by": group})
            shared.require(grouped["filtered_total"] == fixture["diagnostic_count"], "native " + group + " counts")
            group_results[group] = grouped
        result.update(saved_read=saved, current_read=current, stored_search=stored, current_search=live,
                      diagnostics_summary=summary, grouped_diagnostics=group_results)
        close_file, closed = probe.send(session_file, "context-source-close")
        shared.require(closed.get("passed") is True and closed["context_source"]["disk_preserved"], "unsaved native fixture cleaned")
        fixture = None
        result["editor_cleanup"] = {**closed["context_source"], "primary": str(close_file)}
        result["budget"] = verify_large_method(call, source, opened["context_source"], result)
        result["status"] = "passed"
    except BaseException as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        if fixture is not None:
            try:
                cleanup_file, cleanup = probe.send(session_file, "context-source-close")
                result["editor_cleanup"] = {"primary": str(cleanup_file), "result": cleanup}
            except BaseException as failure:
                result.update(status="failed", cleanup_error=str(failure))
        shared.write(report, result)
    return result


def verify_large_method(call, source, fixture, result):
    original = source.read_bytes()
    original_text = original.decode("utf-8")
    long_method = "Процедура ContextBudgetLong()\n    // Padding_" + "x" * 90000 + "\nКонецПроцедуры\n"
    augmented = original_text + "\nПроцедура ContextBudgetShort()\nКонецПроцедуры\n\n" + long_method
    module = str(Path(fixture["path"]).relative_to("/" + fixture["project"] + "/src")).replace("\\", "/")
    arguments = {"projectName": fixture["project"], "filePath": module}
    record = {"status": "running", "source_sha256_before": shared.sha(source)}

    def write(value):
        call("write_file", {"path": fixture["path"], "content": value, "overwrite": True})

    def read_when_current(expected_hash=None):
        deadline = time.monotonic() + 60
        while True:
            value = call("bsl_get_method_body", {**arguments, "name": "ContextBudgetLong", "body_offset": 0}, allow_error=True)
            if value.get("body_sha256") and (expected_hash is None or value["body_sha256"] != expected_hash):
                return value
            if time.monotonic() >= deadline:
                raise TimeoutError("Native semantic resource did not observe the changed budget fixture")
            time.sleep(0.25)

    try:
        write(augmented)
        first = read_when_current()
        batch = call("bsl_get_method_body", {**arguments, "names": ["ContextBudgetShort", "ContextBudgetLong", "ContextBudgetMissing"]})
        short, large, missing = batch["methods"]
        shared.require(missing["error"]["code"] == "METHOD_NOT_FOUND", "native missing name explicitly reported")
        expected_head = (40000 - len(short["result"]["text"])) * 5 // 8
        shared.require(large["result"]["body_excerpt_head"] == expected_head,
                       "native shared budget gives unused short/missing allocations to the long method")
        pages = [first]
        complete = first["text"]
        while pages[-1]["has_more"]:
            next_read = pages[-1]["next_read"]
            page = call(next_read["tool"], next_read["arguments"])
            shared.require(page["body_offset"] == len(complete), "native pages are contiguous")
            complete += page["text"]
            pages.append(page)
            shared.require(len(pages) <= (first["original_length"] + 39999) // 40000 + 1, "bounded page progression")
        shared.require(complete.strip() == long_method.strip(), "all native long-method text including the long line restored")
        shared.require(hashlib.sha256(complete.encode("utf-8")).hexdigest() == first["body_sha256"], "page reconstruction hash")
        write(augmented.replace("// Padding_", "// Changed_"))
        changed = read_when_current(first["body_sha256"])
        stale = call("bsl_get_method_body", first["next_read"]["arguments"], allow_error=True)
        shared.require(stale.get("error") == "SOURCE_CHANGED", "actual edit between native pages rejects stale continuation")
        record.update(status="passed", batch=batch, pages=pages, changed_body_sha256=changed["body_sha256"],
                      stale_continuation=stale, reconstructed_length=len(complete))
    finally:
        write(original_text)
        record["source_preserved"] = source.read_bytes() == original
        result["budget"] = record
        shared.require(record["source_preserved"], "native budget fixture restores exact source bytes")
    return record


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    arguments = parser.parse_args()
    profile = json.loads(arguments.profile.read_text(encoding="utf-8"))
    if profile.get("gui_session"):
        result = verify_gui_context(profile, arguments.output.resolve())
        print(json.dumps({"status": result["status"], "result": str(arguments.output / "result.json")}))
        return 0 if result["status"] == "passed" else 1
    if profile.get("verify_dcs", False) and not profile.get("verify_adoption", False):
        parser.error("The native DCS fixture requires its assigned adopted owner")
    prepare = None
    if any(profile.get(name, False) for name in
           ["verify_managed_source", "verify_adoption", "verify_method_batch", "verify_form_services"]):
        native = shared.load("native_context_preparation", ROOT / "run-worker-yaxunit-acceptance.py")
        prepare = native.prepare
    result = shared.run(arguments.profile.resolve(), arguments.output.resolve(), prepare=prepare, verify=verify)
    return 0 if result["status"] == "passed" else 1


if __name__ == "__main__":
    raise SystemExit(main())

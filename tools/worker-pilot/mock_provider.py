"""Deterministic local provider for the isolated worker integration experiment."""

import argparse
from copy import deepcopy
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
from pathlib import Path
import threading
import time

MODEL = "synthetic-tool-model"
FILE_PATH = "WorkerPilot/src/Module.bsl"
INITIAL_SOURCE = "Функция Сложить(Первое, Второе) Экспорт\n    Возврат Первое - Второе;\nКонецФункции\n"
EXPECTED_SOURCE = INITIAL_SOURCE.replace("Первое - Второе", "Первое + Второе")
DELIVERY_MARKER = "// CONTROLLED_DELIVERY_FIXTURE"


def bsp_api_message(task, payload):
    _, project, module, method = task.split("|")
    completed = {message.get("tool_call_id"): json.loads(message["content"])
                 for message in payload["messages"] if message.get("role") == "tool"}
    stages = [
        ("bsp-skill", "skill", {"name": "bsp", "resource": "references/print-reports.md", "start_line": 1, "line_count": 70}),
        ("bsp-metadata", "edt_metadata_details", {"projectName": project, "objectFqns": ["CommonModule." + module], "full": False}),
        ("bsp-exports", "bsl_module_exports", {"projectName": project, "filePath": "CommonModules/" + module + "/Module.bsl",
                                               "name_contains": method, "limit": 10}),
        ("bsp-body", "bsl_get_method_body", {"projectName": project, "filePath": "CommonModules/" + module + "/Module.bsl",
                                             "name": method, "context_lines": 0}),
        ("bsp-region", "read_file", {"path": project + "/src/CommonModules/" + module + "/Module.bsl",
                                      "start_line": 1, "end_line": 25}),
    ]
    for identifier, name, arguments in stages:
        if identifier not in completed:
            return {"role": "assistant", "content": "", "tool_calls": [{"id": identifier, "type": "function", "function": {
                "name": name, "arguments": json.dumps(arguments, ensure_ascii=False)}}]}, "tool_calls"
        result = completed[identifier]
        if result.get("ok") is not True:
            raise ValueError("Native BSP fixture tool failed: " + identifier)
        if identifier == "bsp-exports":
            exports = json.loads(result["data"])
            methods = [item for item in exports["items"] if item.get("name") == method and item.get("export") is True]
            if not methods:
                question = {"reason": "missing_information",
                            "question": "Which existing public BSP API should replace " + module + "." + method + "?",
                            "evidence": "The native export query in " + project + " returned no matching exported method.",
                            "impact": "The assigned API cannot be called from the proposed extension.",
                            "options": "Choose a verified public method or revise the architecture.",
                            "partial_work": "Read the pinned BSP printing reference and actual parent metadata and exports."}
                return {"role": "assistant", "content": "", "tool_calls": [{"id": "bsp-architect", "type": "function", "function": {
                    "name": "ask_architect", "arguments": json.dumps(question, ensure_ascii=False)}}]}, "tool_calls"
    return {"role": "assistant", "content": "NATIVE_BSP_API_READ_FINISHED. Independently verify the real module context, public region and signature."}, "stop"


def adoption_message(task, payload):
    _, fqn = task.split("|")
    completed = {message.get("tool_call_id"): json.loads(message["content"])
                 for message in payload["messages"] if message.get("role") == "tool"}
    stages = [("adopt-validate", "adopt"), ("adopt-execute", "adopt"),
              ("state-validate", "set_state"), ("state-execute", "set_state")]
    for identifier, command in stages:
        if identifier in completed:
            if completed[identifier].get("ok") is not True:
                raise ValueError("Native adoption fixture operation failed: " + identifier)
            continue
        arguments = {"command": command, "source_object_fqn": fqn}
        if command == "set_state":
            arguments.update(property_name="synonym", state="CHECKED")
        if identifier.endswith("validate"):
            name = "edt_validate_request"
            arguments = {"operation": "extension_manage", "payload": arguments}
        else:
            name = "extension_manage"
            validation = json.loads(completed[identifier.replace("execute", "validate")]["data"])
            if validation.get("valid") is not True or not validation.get("validationToken"):
                raise ValueError("Native adoption fixture requires an actual validation token")
            arguments["validation_token"] = validation["validationToken"]
        return {"role": "assistant", "content": "", "tool_calls": [
            {"id": identifier, "type": "function", "function": {
                "name": name, "arguments": json.dumps(arguments, ensure_ascii=False)}}]}, "tool_calls"
    return {"role": "assistant", "content": "NATIVE_ADOPTION_FINISHED. Independent model read-back is required."}, "stop"


def dcs_message(task, payload):
    _, project, owner = task.split("|")
    completed = {message.get("tool_call_id"): json.loads(message["content"])
                 for message in payload["messages"] if message.get("role") == "tool"}
    operations = [("schema", {"command": "create_schema", "template_name": "NativeWorkerSchema"}),
                  ("dataset", {"command": "upsert_dataset", "dataset_name": "Totals", "query": "SELECT 350 AS Total"}),
                  ("parameter", {"command": "upsert_param", "parameter_name": "Discount", "expression": "10"}),
                  ("field", {"command": "upsert_field", "data_path": "DiscountedTotal", "expression": "Total * 0.9"})]
    for label, parameters in operations:
        for phase in ["validate", "execute"]:
            identifier = "dcs-" + label + "-" + phase
            if identifier in completed:
                if completed[identifier].get("ok") is not True:
                    raise ValueError("Native DCS fixture operation failed: " + identifier)
                continue
            arguments = {"project": project, "owner_fqn": owner, **parameters}
            if phase == "validate":
                name = "edt_validate_request"
                arguments = {"project": project, "operation": "dcs_manage", "payload": arguments}
            else:
                name = "dcs_manage"
                validation = json.loads(completed[identifier.replace("execute", "validate")]["data"])
                if validation.get("valid") is not True or not validation.get("validationToken"):
                    raise ValueError("Native DCS fixture requires an actual validation token")
                arguments["validation_token"] = validation["validationToken"]
            return {"role": "assistant", "content": "", "tool_calls": [{"id": identifier, "type": "function", "function": {
                "name": name, "arguments": json.dumps(arguments, ensure_ascii=False)}}]}, "tool_calls"
    if "dcs-summary" not in completed:
        return {"role": "assistant", "content": "", "tool_calls": [{"id": "dcs-summary", "type": "function", "function": {
            "name": "dcs_manage", "arguments": json.dumps({"project": project, "owner_fqn": owner, "command": "get_summary"})}}]}, "tool_calls"
    if completed["dcs-summary"].get("ok") is not True:
        raise ValueError("Native DCS summary failed")
    return {"role": "assistant", "content": "NATIVE_DCS_FINISHED. Independently validate the native schema artifact."}, "stop"


def delivery_message(task, payload, names):
    parts = task.split("|")
    if len(parts) not in (3, 4):
        raise ValueError("Invalid controlled delivery fixture")
    _, project, module = parts[:3]
    test = parts[3] if len(parts) == 4 else None
    if "edt_update_extension" in names:
        if test and "run_yaxunit_tests" not in names:
            name = "run_yaxunit_tests"
            arguments = {"project_name": project, "tests": [test], "expected_contexts": {test: "Сервер"}, "timeout_s": 120}
        else:
            status = "Primary test results require independent acceptance." if test else "Assigned tests still require execution."
            return {"role": "assistant", "content": "CONTROLLED_DELIVERY_FINISHED. " + status}, "stop"
    elif "write_file" in names:
        name, arguments = "edt_update_extension", {}
    elif "read_file" in names:
        source = next(message["content"] for message in payload["messages"]
                      if message.get("role") == "tool" and message.get("tool_call_id") == "controlled-read")
        result = json.loads(source)
        if result.get("ok") is not True:
            raise ValueError("Controlled fixture source read failed")
        lines = [match.group(1) for line in str(result.get("data", "")).splitlines()
                 if (match := re.match(r"^\s*\d+ \| (.*)$", line))]
        if not lines:
            raise ValueError("Controlled fixture requires the actual numbered source")
        name = "write_file"
        arguments = {"path": project + "/" + module,
                     "content": "\n".join(lines) + "\n" + DELIVERY_MARKER + "\n", "overwrite": True}
    else:
        name, arguments = "read_file", {"path": project + "/" + module}
    identifier = "controlled-read" if name == "read_file" else "controlled-" + name
    return {"role": "assistant", "content": "", "tool_calls": [
        {"id": identifier, "type": "function", "function": {
            "name": name, "arguments": json.dumps(arguments, ensure_ascii=False)}}]}, "tool_calls"


def completion(payload):
    """Produce a three-turn fixture, with tool executions performed by CodePilot."""
    if payload.get("model") != MODEL:
        raise ValueError("Unexpected fixture model")
    if payload.get("stream"):
        raise ValueError("The fixture requires buffered requests")
    names = {
        call.get("function", {}).get("name")
        for message in payload.get("messages", [])
        for call in message.get("tool_calls", [])
    }
    reset = any(message.get("role") == "user" and str(message.get("content", "")).startswith("RESET_FIXTURE")
                for message in payload.get("messages", []))
    architect = any(message.get("role") == "user" and str(message.get("content", "")).startswith("ASK_ARCHITECT_FIXTURE")
                    for message in payload.get("messages", []))
    clarified = any(message.get("role") == "user" and "Recorded architect reply" in str(message.get("content", ""))
                    for message in payload.get("messages", []))
    verify_tools = any(message.get("role") == "user" and str(message.get("content", "")).startswith("VERIFY_TOOLS_FIXTURE")
                       for message in payload.get("messages", []))
    yax_task = next((str(message["content"]).splitlines()[0] for message in payload.get("messages", [])
                     if message.get("role") == "user" and str(message.get("content", "")).startswith("RUN_YAX_FIXTURE|")), None)
    parent_task = next((str(message["content"]).splitlines()[0] for message in payload.get("messages", [])
                       if message.get("role") == "user" and str(message.get("content", "")).startswith("READ_PARENT_FIXTURE|")), None)
    delivery_task = next((str(message["content"]).splitlines()[0] for message in payload.get("messages", [])
                         if message.get("role") == "user" and str(message.get("content", "")).startswith("DELIVER_NATIVE_FIXTURE|")), None)
    knowledge_task = next((str(message["content"]).splitlines()[0] for message in payload.get("messages", [])
                           if message.get("role") == "user" and str(message.get("content", "")).startswith("READ_KNOWLEDGE_FIXTURE|")), None)
    adoption_task = next((str(message["content"]).splitlines()[0] for message in payload.get("messages", [])
                          if message.get("role") == "user" and str(message.get("content", "")).startswith("ADOPT_NATIVE_FIXTURE|")), None)
    ui_task = next((str(message["content"]).splitlines()[0] for message in payload.get("messages", [])
                    if message.get("role") == "user" and str(message.get("content", "")).startswith("UI_NATIVE_FIXTURE|")), None)
    dcs_task = next((str(message["content"]).splitlines()[0] for message in payload.get("messages", [])
                     if message.get("role") == "user" and str(message.get("content", "")).startswith("DCS_NATIVE_FIXTURE|")), None)
    bsp_task = next((str(message["content"]).splitlines()[0] for message in payload.get("messages", [])
                     if message.get("role") == "user" and str(message.get("content", "")).startswith("BSP_API_NATIVE_FIXTURE|")), None)
    message = {"role": "assistant", "content": ""}
    if bsp_task:
        message, finish_reason = bsp_api_message(bsp_task, payload)
    elif dcs_task:
        message, finish_reason = dcs_message(dcs_task, payload)
    elif ui_task and "edt_ui_run" in names:
        message["content"] = "NATIVE_UI_FINISHED. The architect must verify the primary UI receipt and cleanup."
        finish_reason = "stop"
    elif ui_task:
        arguments = json.loads(ui_task.split("|", 1)[1])
        message["tool_calls"] = [{"id": "fixture-ui-run", "type": "function", "function": {
            "name": "edt_ui_run", "arguments": json.dumps(arguments, ensure_ascii=False)}}]
        finish_reason = "tool_calls"
    elif adoption_task:
        message, finish_reason = adoption_message(adoption_task, payload)
    elif knowledge_task and "skill" in names:
        message["content"] = "KNOWLEDGE_FIXTURE_FINISHED. The host must verify the frozen resource receipt."
        finish_reason = "stop"
    elif knowledge_task:
        _, name, resource = knowledge_task.split("|")
        arguments = {"name": name, "start_line": 1, "line_count": 25}
        if resource:
            arguments["resource"] = resource
        message["tool_calls"] = [{"id": "fixture-skill-read", "type": "function", "function": {
            "name": "skill", "arguments": json.dumps(arguments, ensure_ascii=False)}}]
        finish_reason = "tool_calls"
    elif delivery_task:
        message, finish_reason = delivery_message(delivery_task, payload, names)
    elif parent_task and "read_file" in names:
        message["content"] = "PARENT_CONTEXT_FIXTURE_FINISHED. Independent source verification is required."
        finish_reason = "stop"
    elif parent_task:
        arguments = {"path": parent_task.split("|", 1)[1]}
        message["tool_calls"] = [{"id": "fixture-parent-read", "type": "function", "function": {
            "name": "read_file", "arguments": json.dumps(arguments, ensure_ascii=False)}}]
        finish_reason = "tool_calls"
    elif yax_task and "run_yaxunit_tests" in names:
        message["content"] = "NATIVE_YAX_FIXTURE_FINISHED. The actual tool result requires independent review."
        finish_reason = "stop"
    elif yax_task:
        _, project, test = yax_task.split("|")
        arguments = {"project_name": project, "tests": [test], "expected_contexts": {test: "Сервер"}, "timeout_s": 120}
        message["tool_calls"] = [{"id": "fixture-yax", "type": "function", "function": {
            "name": "run_yaxunit_tests", "arguments": json.dumps(arguments, ensure_ascii=False)}}]
        finish_reason = "tool_calls"
    elif verify_tools and "write_file" in names:
        message["content"] = "TOOLS_FIXTURE_FINISHED. Independent tool and file verification is required."
        finish_reason = "stop"
    elif verify_tools:
        calls = [
            ("fixture-write", "write_file", {"path": FILE_PATH, "content": EXPECTED_SOURCE, "overwrite": True}),
            ("fixture-project", "get_diagnostics", {"project_name": "WorkerPilot", "include_runtime_markers": False}),
            ("fixture-file", "get_diagnostics", {"scope": "file", "path": FILE_PATH, "include_runtime_markers": False}),
            ("fixture-module", "get_diagnostics", {"scope": "module", "project_name": "WorkerPilot", "path": FILE_PATH, "include_runtime_markers": False}),
            ("fixture-other-project", "get_diagnostics", {"project_name": "OtherProject"}),
            ("fixture-all", "get_diagnostics", {"scope": "all", "project_name": "WorkerPilot"}),
            ("fixture-outside-read", "read_file", {"path": "../OtherProject/Module.bsl"}),
            ("fixture-outside-write", "write_file", {"path": "../OtherProject/Module.bsl", "content": "forbidden", "overwrite": True}),
            ("fixture-empty-write", "write_file", {"path": FILE_PATH, "content": "", "overwrite": True}),
        ]
        message["tool_calls"] = [{"id": identifier, "type": "function", "function": {
            "name": name, "arguments": json.dumps(arguments, ensure_ascii=False)}}
            for identifier, name, arguments in calls]
        finish_reason = "tool_calls"
    elif architect and clarified:
        message["content"] = "ARCHITECT_FIXTURE_RESUMED. The architect reply was received. No file changes were needed."
        finish_reason = "stop"
    elif architect and "read_file" in names:
        question = {"reason": "architecture_conflict", "question": "Keep the existing exported entry point?",
                    "evidence": "The assigned source exposes a public function.",
                    "impact": "Changing the entry point would affect existing callers.",
                    "options": "Keep the exported function and clarify the task.",
                    "partial_work": "Source was read. No file changes have been performed."}
        message["tool_calls"] = [
            {"id": "fixture-question", "type": "function", "function": {
                "name": "ask_architect", "arguments": json.dumps(question)}},
            {"id": "fixture-dependent-edit", "type": "function", "function": {
                "name": "edit_file", "arguments": json.dumps({"path": FILE_PATH, "content": EXPECTED_SOURCE}, ensure_ascii=False)}},
        ]
        finish_reason = "tool_calls"
    elif "write_file" in names:
        message["content"] = "FIXTURE_FINISHED. Read and write completed. Independent verification is required."
        finish_reason = "stop"
    else:
        name = "write_file" if "read_file" in names else "read_file"
        arguments = {"path": FILE_PATH}
        if name == "write_file":
            arguments["content"] = INITIAL_SOURCE if reset else EXPECTED_SOURCE
            arguments["overwrite"] = True
        message["tool_calls"] = [{
            "id": "fixture-" + name,
            "type": "function",
            "function": {"name": name, "arguments": json.dumps(arguments, ensure_ascii=False)},
        }]
        finish_reason = "tool_calls"
    return {
        "id": "local-fixture-completion",
        "object": "chat.completion",
        "model": MODEL,
        "choices": [{"index": 0, "message": message, "finish_reason": finish_reason}],
    }


def accounting_responses(path):
    path = Path(path)
    if path.stat().st_size > 2 * 1024 * 1024:
        raise ValueError("Recorded accounting fixture is too large")
    value = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(value, dict):
        raise ValueError("A recorded accounting object is required")
    responses = value.get("responses")
    if value.get("schema_version") != 1 or not isinstance(responses, list) or not 1 <= len(responses) <= 100:
        raise ValueError("Bounded recorded accounting responses are required")
    for response in responses:
        if (not isinstance(response, dict) or set(response) != {"id", "model", "usage", "finish_reason"}
                or not isinstance(response["id"], str) or not isinstance(response["model"], str)
                or not isinstance(response["usage"], dict)
                or response["finish_reason"] not in {"stop", "tool_calls"}):
            raise ValueError("Invalid recorded accounting response")
    return responses


def with_accounting(response, recorded):
    if response["choices"][0]["finish_reason"] != recorded["finish_reason"]:
        raise ValueError("Recorded accounting does not match the synthetic response stage")
    result = deepcopy(response)
    result.update({name: deepcopy(recorded[name]) for name in ["id", "model", "usage"]})
    return result


def serve(port, log_path, delay_ms=0, capture_requests=False, accounting_file=None):
    log_path = Path(log_path)
    log_path.parent.mkdir(parents=True, exist_ok=True)
    log_lock = threading.Lock()
    recorded = accounting_responses(accounting_file) if accounting_file is not None else None
    replay_index = 0

    def record(event):
        with log_lock, log_path.open("a", encoding="utf-8") as log:
            log.write(json.dumps(event) + "\n")

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, format_string, *arguments):
            pass

        def reply(self, status, payload):
            data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            if self.path == "/health":
                self.reply(200, {"status": "ready", "synthetic": True, "model": MODEL})
            else:
                self.reply(404, {"error": "Unknown fixture route"})

        def do_POST(self):
            nonlocal replay_index
            if self.path != "/v1/chat/completions":
                self.reply(404, {"error": "Unknown fixture route"})
                return
            request_started = time.perf_counter_ns()
            body = None
            payload = None
            try:
                try:
                    size = int(self.headers.get("Content-Length", "0"))
                except ValueError:
                    raise ValueError("Invalid fixture Content-Length") from None
                if size < 1 or size > 2 * 1024 * 1024:
                    raise ValueError("Invalid fixture request size")
                body = self.rfile.read(size)
                if len(body) != size:
                    raise ValueError("Incomplete fixture request body")
                payload = json.loads(body.decode("utf-8"))
                if not isinstance(payload, dict):
                    raise ValueError("A fixture request object is required")
                start = time.perf_counter_ns()
                response = completion(payload)
                if recorded is not None:
                    with log_lock:
                        if replay_index >= len(recorded):
                            raise ValueError("Recorded accounting sequence exhausted")
                        response = with_accounting(response, recorded[replay_index])
                        replay_index += 1
                time.sleep(delay_ms / 1000)
                self.reply(200, response)
                event = {
                    "at": datetime.now(timezone.utc).isoformat(),
                    "kind": "synthetic_model_request",
                    "model": MODEL,
                    "duration_ms": (time.perf_counter_ns() - start) / 1_000_000,
                    "finish_reason": response["choices"][0]["finish_reason"],
                    "synthetic": True,
                    "accounting_source": "saved_response_replay" if recorded is not None else "unavailable",
                }
                if capture_requests:
                    event["request"] = payload
                    event["response"] = response
                record(event)
            except (ValueError, KeyError, TypeError, UnicodeError, AttributeError) as failure:
                if isinstance(failure, json.JSONDecodeError):
                    reason = "Invalid fixture JSON at line " + str(failure.lineno) + ", column " + str(failure.colno)
                elif isinstance(failure, UnicodeError):
                    reason = "Invalid UTF-8 fixture request"
                else:
                    reason = str(failure)
                event = {"at": datetime.now(timezone.utc).isoformat(),
                         "kind": "synthetic_model_request_rejected", "model": MODEL, "synthetic": True,
                         "http_status": 400, "error_type": type(failure).__name__, "reason": reason,
                         "duration_ms": (time.perf_counter_ns() - request_started) / 1_000_000,
                         "duration_scope": "request processing before rejection response"}
                if capture_requests:
                    if payload is not None:
                        event["request"] = payload
                    elif body is not None:
                        event["request_body"] = body.decode("utf-8", errors="replace")
                record(event)
                self.reply(400, {"error": "Invalid fixture request"})
            except (BrokenPipeError, ConnectionResetError):
                pass

    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    try:
        server.serve_forever(poll_interval=0.1)
    finally:
        server.server_close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8877)
    parser.add_argument("--log", required=True, type=Path)
    parser.add_argument("--delay-ms", type=int, default=0)
    parser.add_argument("--capture-requests", action="store_true", help="Save complete synthetic request/response bodies")
    parser.add_argument("--accounting-fixtures", type=Path)
    arguments = parser.parse_args()
    if not 1024 <= arguments.port <= 65535 or not 0 <= arguments.delay_ms <= 60000:
        parser.error("Invalid fixture bounds")
    serve(arguments.port, arguments.log, arguments.delay_ms, arguments.capture_requests, arguments.accounting_fixtures)


if __name__ == "__main__":
    main()

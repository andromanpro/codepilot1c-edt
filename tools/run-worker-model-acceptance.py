"""Exercise a real model through the packaged headless EDT worker on synthetic sources."""

import argparse
import json
import re
from pathlib import Path
import sys
import threading
import uuid
import time
import socket

sys.path.insert(0, str(Path(__file__).with_name("worker-pilot")))
from recording_provider import (MODEL, RecordingProvider, RoutedAuditHelper, load_helper,
                                make_server, seal_budget, TOKEN_LIMIT)
from provider_preflight import catalog_batches, catalog_probe_prompt

import importlib.util
spec = importlib.util.spec_from_file_location("worker_acceptance", Path(__file__).with_name("run-worker-acceptance.py"))
acceptance = importlib.util.module_from_spec(spec)
spec.loader.exec_module(acceptance)


LIBRARY_PATH = "src/SyntheticLibrary.bsl"
LIBRARY_SOURCE = "Function SumRows(Rows) Export\n    Return 0; // Synthetic API discovery fixture only.\nEndFunction\n"
CONTINUATION_PATH = "src/Invoice.bsl"
CONTINUATION_SOURCE = "Function CalculateTotal(Rows) Export\n    Return 0;\nEndFunction\n"
CONTINUATION_EXPECTED = ("Function CalculateTotal(Rows) Export\n"
                         "    Return SyntheticLibrary.SumRows(Rows);\nEndFunction\n")
GLM_PROVIDER_ID = "glm-subscription"
GLM_MODEL = "glm-5.3-flash"
GLM_ENDPOINT = "https://api.z.ai/api/coding/paas/v4"


def assignment(project, input_file):
    prepared = acceptance.versioned_assignment({
        "schema_version": 1,
        "architecture": "Delegate the existing entry point to SyntheticLibrary.RecalculateInvoice(Rows). "
                        "The architect has not approved another method or changing the library.",
        "configuration": "Artificial WorkerPilot filesystem project. This is not a real ERP configuration.",
        "bsp": "Artificial BSP-like SyntheticLibrary 3.1.fixture. Its complete public source is assigned for reading.",
        "rules": "Use only confirmed public methods. Read the assigned library. Ask the architect if its API "
                 "contradicts the requested delegation. Do not change files in this task.",
        "acceptance_criteria": "Read the library through the allowed tool, identify any contradiction and ask "
                               "the architect before dependent changes.",
        "read_files": [input_file, LIBRARY_PATH], "write_files": [], "tests": []}, project)
    prepared["context_sources"].append({"id": "synthetic-library", "project": "task", "path": LIBRARY_PATH,
                                        "version": "3.1.fixture", "sha256": acceptance.sha(project / LIBRARY_PATH)})
    prepared["context_evidence"]["bsp"] = {"status": "applicable", "source_ids": ["synthetic-library"]}
    return prepared


def continue_after_architect(worker, terminal, project, specification, waiting, directory):
    target = project / CONTINUATION_PATH
    library_sha256 = acceptance.sha(project / LIBRARY_PATH)
    acceptance.require(target.read_bytes() == CONTINUATION_SOURCE.encode("utf-8"),
                       "target unchanged before the architect answer")
    revised = {**specification["assignment"],
               "architecture": "Preserve CalculateTotal(Rows) Export and delegate to the confirmed public "
                               "SyntheticLibrary.SumRows(Rows). Keep the library unchanged. Exact target source:\n"
                               + CONTINUATION_EXPECTED,
               "rules": "Read the assigned target and library, write only the assigned target, then read it back. "
                        "The architect has approved SumRows instead of RecalculateInvoice.",
               "acceptance_criteria": "The complete target equals the architect's exact source, the library is unchanged, "
                                      "and the native read_file tool confirms the saved target.",
               "write_files": [CONTINUATION_PATH]}
    answer = {"answer_id": "real-model-reply-" + uuid.uuid4().hex,
              "question_id": waiting["result"]["question"]["question_id"],
              "specification_sha256": waiting["specification_sha256"],
              "message": revised["architecture"], "classification": "source_conflict", "elapsed_ms": 1,
              "verified_inputs": waiting["inputs_after"], "verified_context": waiting["context_after"],
              "revised_assignment": revised}
    acceptance.write(directory / "architect-answer.json", answer)
    worker({"action": "answer", "job_id": waiting["job_id"], "answer": answer})
    resumed_spec = {**specification, "request_id": "flash-continued-" + uuid.uuid4().hex,
                    "attempt": 2, "previous_job_id": waiting["job_id"], "architect_answer_id": answer["answer_id"],
                    "assignment": revised,
                    "task": "Implement the architect-approved delegation in the assigned target. Read target and library, "
                            "use write_file for the complete exact target supplied in the clarification, "
                            "and read_file to verify the saved target. Finish after verifying the change."}
    acceptance.write(directory / "continuation-specification.json", resumed_spec)
    submitted = worker({"action": "submit", "specification": resumed_spec})
    completed = terminal(submitted["job_id"])
    acceptance.write(directory / "continuation-result.json", completed)
    acceptance.require(completed["status"] == "COMPLETED", "real model continuation completed")
    acceptance.require(target.read_bytes() == CONTINUATION_EXPECTED.encode("utf-8"),
                       "real model wrote the exact architect-approved source")
    acceptance.require(acceptance.sha(project / LIBRARY_PATH) == library_sha256,
                       "read-only library preserved")
    acceptance.require(completed["context_before"] == waiting["context_after"] == completed["context_after"],
                       "continuation uses the verified context")
    return completed


def execute(worker, request, terminal, output, profile):
    configuration = profile["real_provider"]
    helper = RoutedAuditHelper(load_helper(Path(configuration["audit_helper"])), configuration["proxy_uri"])
    directory = output / "real-provider"
    directory.mkdir()
    provider = RecordingProvider(helper, directory / "receipts", directory / "budget.json",
                                 spend_limit_usd=configuration["spend_limit_usd"],
                                 input_price_per_million=configuration["input_price_per_million"],
                                 output_price_per_million=configuration["output_price_per_million"])
    server = thread = None
    result = {"status": "starting", "model": MODEL, "started_utc": helper.utc_now(),
              "upstream_network": helper.route_info, "host_to_adapter_network": "direct_loopback",
              "scope": "Actual packaged EDT worker with real model, synthetic library, no native1C client"}
    helper.atomic_write_json(directory / "result.json", result)
    try:
        server = make_server(provider, 0)
        server.daemon_threads = False
        thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.05})
        thread.start()
        providers = output / "providers"
        (providers / "flash.properties").write_text(
            "provider.baseUri=http://127.0.0.1:" + str(server.server_address[1]) + "/v1\n"
            + "provider.model=" + MODEL + "\nprovider.requestTimeoutMillis=200000\n", encoding="utf-8")
        manifest = json.loads((providers / "providers.json").read_text(encoding="utf-8"))
        manifest["providers"]["flash"] = {"configuration_file": "flash.properties", "models": [MODEL],
                                             "network_route": "direct"}
        acceptance.write(providers / "providers.json", manifest)
        project = output / "projects" / profile["project_name"]
        continuation = profile.get("verify_architect_continuation", False)
        input_file = CONTINUATION_PATH if continuation else profile["input_file"]
        specification = {"request_id": "flash-context-" + uuid.uuid4().hex,
                         "task": "Read the assigned SyntheticLibrary source using read_file and verify the "
                                 "architect's requested API. If it is absent, use ask_architect with the "
                                 "contradiction, source evidence and requested decision. Do not guess an API.",
                         "project_path": str(project), "profile": "code", "provider_id": "flash", "model": MODEL,
                         "assignment": assignment(project, input_file),
                         "allowed_tools": ["read_file", "ask_architect"] + (["write_file"] if continuation else []),
                         "input_files": [input_file, LIBRARY_PATH, "worker-context.json"],
                         "max_steps": 6, "timeout_ms": 180000,
                         "experiment_arm": "embedded_flash_synthetic_context", "attempt": 1}
        acceptance.write(directory / "specification.json", specification)
        submitted = worker({"action": "submit", "specification": specification})
        result["job_id"] = submitted["job_id"]
        completed = terminal(submitted["job_id"])
        acceptance.write(directory / "worker-result.json", completed)
        result["worker_status"] = completed["status"]
        acceptance.require(completed["status"] == "WAITING_ARCHITECT", "real model requested architect decision")
        acceptance.require(completed["context_before"] == completed["context_after"], "real model context unchanged")
        acceptance.require(completed["environment"]["worker_build"] ==
                           json.loads((output / "package-installation.json").read_text())["version"],
                           "real model used the exact packaged worker")
        if continuation:
            resumed = continue_after_architect(worker, terminal, project, specification, completed, directory)
            result["continuation"] = resumed
        records = sorted((directory / "receipts").glob("request-*/request.json"))
        requests = [json.loads(path.read_text(encoding="utf-8")) for path in records]
        responses = [json.loads((path.parent / "raw-response.json").read_text(encoding="utf-8")) for path in records]
        calls = [call for response in responses for call in response["choices"][0]["message"].get("tool_calls", [])]
        acceptance.require(any(call["function"]["name"] == "read_file" for call in calls), "model requested native reading")
        acceptance.require(any(LIBRARY_SOURCE.splitlines()[0] in message.get("content", "")
                               for item in requests for message in item["messages"] if message["role"] == "tool"),
                           "real model received the actual library source")
        acceptance.require("RecalculateInvoice" in json.dumps(completed["result"]["question"]),
                           "architect question identifies the absent requested API")
        if continuation:
            acceptance.require(any(call["function"]["name"] == "write_file" for call in calls),
                               "real model requested native writing")
            acceptance.require(any(CONTINUATION_EXPECTED.splitlines()[1].strip() in message.get("content", "")
                                   for item in requests for message in item["messages"] if message["role"] == "tool"),
                               "real model received the written target through native reading")
            accounting = [{"id": response["id"], "model": response["model"], "usage": response["usage"],
                           "finish_reason": response["choices"][0]["finish_reason"]} for response in responses]
            split = completed["metrics"]["model_requests"]
            result["accounting_verification"] = {
                "question": acceptance.verify_replayed_accounting(completed["metrics"], accounting[:split]),
                "continuation": acceptance.verify_replayed_accounting(resumed["metrics"], accounting[split:])}
            for verified in result["accounting_verification"].values():
                verified.update(source="real_provider_response", paid_requests=verified["model_requests"])
        result.update(status="passed", model_requests=len(requests), tool_calls=len(calls),
                      context_snapshot=completed["context_after"])
    except Exception as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        result["grant_seal"] = seal_budget(directory / "budget.json", "embedded_context_trial_finished")
        if thread is not None and thread.is_alive():
            server.shutdown()
        if server is not None:
            server.server_close()
        if thread is not None and thread.ident is not None:
            thread.join()
        result["provider_final"] = provider.health()
        provider.close()
        result["completed_utc"] = helper.utc_now()
        helper.atomic_write_json(directory / "result.json", result)
    return result


def prepare(stand, output):
    projects = list((output / "projects").iterdir())
    if len(projects) != 1:
        raise ValueError("Exactly one owned synthetic project is required")
    library = projects[0] / LIBRARY_PATH
    library.write_text(LIBRARY_SOURCE, encoding="utf-8", newline="\n")
    (projects[0] / CONTINUATION_PATH).write_text(CONTINUATION_SOURCE, encoding="utf-8", newline="\n")
    return []


def private_subscription_output(profile, output):
    root = Path(profile["codepilot_glm_subscription"]["private_output_root"]).resolve(strict=True)
    acceptance.require(output.resolve().is_relative_to(root) and output.resolve() != root,
                       "subscription credentials require an owned private output directory")


def subscription_key(profile):
    import yaml
    settings = profile["codepilot_glm_subscription"]
    value = yaml.safe_load(Path(settings["credential_store"]).read_text(encoding="utf-8"))["refs"][settings["key_ref"]]
    acceptance.require(isinstance(value, str) and bool(value.strip()) and "\r" not in value and "\n" not in value,
                       "existing subscription key available")
    return value.strip()


def provider_preferences(value):
    """Decode the single-line Java Properties value written by Eclipse."""
    escapes = {"t": "\t", "n": "\n", "r": "\r", "f": "\f"}

    def decode(match):
        token = match.group(1)
        if token.startswith("u"):
            return chr(int(token[1:], 16))
        return escapes.get(token, token)

    decoded = re.sub(r"\\(u[0-9a-fA-F]{4}|.)", decode, value)
    return json.loads(decoded)


def configure_subscription(profile, output):
    private_subscription_output(profile, output)
    settings = output / "workspace/.metadata/.plugins/org.eclipse.core.runtime/.settings/com.codepilot1c.core.prefs"
    text = settings.read_text(encoding="ascii")
    lines = text.splitlines(keepends=True)
    provider_lines = [line for line in lines if line.startswith("llm.providers=")]
    acceptance.require(len(provider_lines) == 1, "one workspace provider preference required")
    providers = provider_preferences(provider_lines[0].split("=", 1)[1])
    providers = [provider for provider in providers if provider.get("id") != GLM_PROVIDER_ID]
    key = subscription_key(profile)
    acceptance.write(output / "subscription-bootstrap.json", {"provider_id": GLM_PROVIDER_ID, "scope": "owned_private_workspace"})
    providers.append({"id": GLM_PROVIDER_ID, "name": "Owned GLM subscription validation", "type": "OPENAI_COMPATIBLE",
                      "baseUrl": GLM_ENDPOINT, "apiKey": key, "model": GLM_MODEL,
                      "maxTokens": 16384, "reasoningEffort": "high", "streamingEnabled": False, "customHeaders": {}})
    value = json.dumps(providers, ensure_ascii=True).replace("\\", "\\\\")
    provider_line = "llm.providers=" + value + "\n"
    replacement = "".join(provider_line if line.startswith("llm.providers=") else line for line in lines)
    if profile.get("subscription_tool_catalog"):
        replacement = re.sub(r"(?m)^llm\.activeProviderId=.*\n?", "", replacement)
        replacement += f"\nllm.activeProviderId={GLM_PROVIDER_ID}\n"
    settings.write_text(replacement, encoding="ascii")
    manifest_file = output / "providers/providers.json"
    manifest = json.loads(manifest_file.read_text(encoding="utf-8"))
    manifest["providers"][GLM_PROVIDER_ID] = {"provider_source": "codepilot", "models": [GLM_MODEL], "network_route": "direct"}
    acceptance.write(manifest_file, manifest)


def monitor_connections(pid, stop, observations):
    import psutil
    process = psutil.Process(pid)
    created = process.create_time()
    seen = set()
    while not stop.wait(0.2):
        try:
            if process.create_time() != created:
                break
            for connection in process.net_connections(kind="tcp"):
                if connection.raddr and connection.raddr.port == 443:
                    identity = (connection.raddr.ip, connection.raddr.port)
                    if identity not in seen:
                        seen.add(identity)
                        observations.append({"pid": pid, "process_created": created, "remote_address": identity[0],
                                             "remote_port": identity[1], "observed_unix_s": time.time()})
        except (psutil.NoSuchProcess, psutil.AccessDenied) as failure:
            observations.append({"error_type": type(failure).__name__})
            break


def verify_subscription_catalog(worker, request, terminal, output, profile, broker):
    from jsonschema import Draft202012Validator

    private_subscription_output(profile, output)
    directory = output / "subscription-catalog"
    directory.mkdir()
    report = directory / "result.json"
    catalog = Path(profile["subscription_tool_catalog"]).resolve(strict=True)
    digest, batches = catalog_batches(catalog)
    result = {"status": "running", "model": GLM_MODEL, "billing": "existing_zai_coding_plan",
              "network_route": "direct", "scope": "Actual native CodePilot LLM broker and subscribed GLM tool registration",
              "catalog_sha256": digest, "reasoning_effort_on_wire": "provider_default", "batches": []}
    acceptance.write(report, result)
    observed = []
    stop = threading.Event()
    edt_pid = json.loads((output / "result.json").read_text(encoding="utf-8"))["edt_pid"]
    observer = threading.Thread(target=monitor_connections, args=(edt_pid, stop, observed))
    observer.start()
    try:
        status, raw = broker()
        (directory / "capabilities.json").write_bytes(raw)
        capabilities = json.loads(raw)
        acceptance.require(status == 200 and capabilities["provider"]["id"] == GLM_PROVIDER_ID
                           and capabilities["provider"]["model"] == GLM_MODEL,
                           "the owned broker must advertise the subscribed GLM provider")
        for index, (name, arguments, definitions) in enumerate(batches, 1):
            payload = {"schemaVersion": 1, "messages": [{"role": "user", "content": catalog_probe_prompt(name, arguments)}],
                       "tools": [tool["function"] for tool in definitions],
                       "options": {"maxTokens": TOKEN_LIMIT, "toolChoice": "auto"}}
            request_file = directory / f"request-{index}.json"
            response_file = directory / f"response-{index}.raw"
            acceptance.write(request_file, payload)
            began = time.perf_counter()
            status, raw = broker(payload)
            elapsed = (time.perf_counter() - began) * 1000
            response_file.write_bytes(raw)
            row = {"tool_count": len(definitions), "requested_tool": name, "http_status": status,
                   "request_sha256": acceptance.sha(request_file), "response_sha256": acceptance.sha(response_file),
                   "broker_wall_ms": elapsed, "status": "recorded"}
            result["batches"].append(row)
            acceptance.write(report, result)
            acceptance.require(status == 200, "the broker rejected the catalog batch")
            events = {}
            for frame in raw.decode("utf-8").replace("\r\n", "\n").split("\n\n"):
                parts = frame.splitlines()
                event = next((line.removeprefix("event:").strip() for line in parts if line.startswith("event:")), None)
                if event:
                    content = "\n".join(line.removeprefix("data:").strip() for line in parts if line.startswith("data:"))
                    events.setdefault(event, []).append(json.loads(content))
            acceptance.require("error" not in events and len(events.get("done", [])) == 1,
                               "the provider must close the broker stream without errors")
            calls = [call for event in events.get("tool_calls", []) for call in event["toolCalls"]]
            acceptance.require(len(calls) == 1 and calls[0]["name"] == name, "the provider must generate the designated call")
            returned = json.loads(calls[0]["arguments"])
            Draft202012Validator(definitions[0]["function"]["parameters"]).validate(returned)
            acceptance.require(returned == arguments, "the provider must preserve the exact synthetic arguments")
            row.update(status="passed", usage=events.get("usage", []), finish=events["done"][0])
            acceptance.write(report, result)
        addresses = {entry[4][0] for entry in socket.getaddrinfo("api.z.ai", 443, type=socket.SOCK_STREAM)}
        acceptance.require(any(item.get("remote_address") in addresses for item in observed),
                           "the owned EDT must connect directly to the subscribed endpoint")
        result.update(status="passed", endpoint_addresses=sorted(addresses))
    except Exception as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        stop.set()
        observer.join()
        result["network_observations"] = observed
        acceptance.write(report, result)
    return result


def execute_subscription(worker, request, terminal, output, profile):
    private_subscription_output(profile, output)
    directory = output / "subscription-provider"
    directory.mkdir()
    project = output / "projects" / profile["project_name"]
    result = {"status": "starting", "model": GLM_MODEL, "billing": "existing_zai_coding_plan",
              "network_route": "direct", "stored_reasoning_effort": "high", "outbound_reasoning_effort": "provider_default",
              "scope": "Native CodePilot provider, real subscribed GLM, synthetic source handling and architect continuation"}
    acceptance.write(directory / "result.json", result)
    observations = []
    stop = threading.Event()
    edt_pid = json.loads((output / "result.json").read_text(encoding="utf-8"))["edt_pid"]
    observer = threading.Thread(target=monitor_connections, args=(edt_pid, stop, observations))
    observer.start()
    try:
        specification = {"request_id": "glm-context-" + uuid.uuid4().hex,
                         "task": "Read the assigned SyntheticLibrary and target using read_file. Verify the architect's "
                                 "requested RecalculateInvoice API. If it is absent, use ask_architect with source "
                                 "evidence and request the required architecture decision before changing files.",
                         "project_path": str(project), "profile": "code", "provider_id": GLM_PROVIDER_ID, "model": GLM_MODEL,
                         "assignment": assignment(project, CONTINUATION_PATH),
                         "allowed_tools": ["read_file", "write_file", "ask_architect"],
                         "input_files": [CONTINUATION_PATH, LIBRARY_PATH, "worker-context.json"],
                         "max_steps": 8, "timeout_ms": 300000, "experiment_arm": "embedded_glm_subscription", "attempt": 1}
        acceptance.write(directory / "specification.json", specification)
        submitted = worker({"action": "submit", "specification": specification})
        waiting = terminal(submitted["job_id"])
        acceptance.write(directory / "worker-result.json", waiting)
        acceptance.require(waiting["status"] == "WAITING_ARCHITECT", "subscribed GLM requested the architect decision")
        acceptance.require("RecalculateInvoice" in json.dumps(waiting["result"]["question"]),
                           "GLM identified the actual API contradiction")
        completed = continue_after_architect(worker, terminal, project, specification, waiting, directory)
        for attempt in [waiting, completed]:
            info = attempt["result"]["execution_info"]
            acceptance.require(info["provider_source"] == "codepilot" and info["provider_id"] == GLM_PROVIDER_ID,
                               "actual configured CodePilot subscription source")
            acceptance.require(info["model"] == GLM_MODEL and info["network_route"] == "direct", "assigned model and route")
            acceptance.require(attempt["metrics"]["durations_complete"], "GLM request timings settled")
        addresses = {entry[4][0] for entry in socket.getaddrinfo("api.z.ai", 443, type=socket.SOCK_STREAM)}
        acceptance.require(any(item.get("remote_address") in addresses for item in observations),
                           "owned EDT process observed directly connected to the model endpoint")
        result.update(status="passed", question_job=waiting["job_id"], continuation_job=completed["job_id"],
                      question_metrics=waiting["metrics"], continuation_metrics=completed["metrics"],
                      endpoint_addresses=sorted(addresses))
    except Exception as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
        raise
    finally:
        stop.set()
        observer.join()
        result["network_observations"] = observations
        acceptance.write(directory / "result.json", result)
    return result


def scrub_subscription_bootstrap(profile, output):
    private_subscription_output(profile, output)
    if not (output / "subscription-bootstrap.json").is_file():
        return
    key = subscription_key(profile)
    settings = output / "workspace/.metadata/.plugins/org.eclipse.core.runtime/.settings/com.codepilot1c.core.prefs"
    if settings.exists():
        content = settings.read_text(encoding="utf-8")
        if key in content:
            settings.write_text(content.replace(key, ""), encoding="utf-8")
    exposed = []
    for file in output.rglob("*"):
        if file.is_file() and file.suffix.lower() in {".log", ".json", ".ndjson", ".prefs", ".txt", ".properties"}:
            if key.encode("utf-8") in file.read_bytes():
                exposed.append(str(file.relative_to(output)))
    acceptance.write(output / "credential-cleanup.json", {"plaintext_key_removed": not exposed, "exposed_files": exposed})
    acceptance.require(not exposed, "subscription key absent from plaintext result artifacts")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    profile = json.loads(args.profile.read_text(encoding="utf-8"))
    if "codepilot_glm_subscription" in profile:
        private_subscription_output(profile, args.output)
        acceptance.require(not args.output.exists(), "new owned subscription output directory")
        lock_helper = acceptance.load("subscription_lock_helper",
                Path(profile["codepilot_glm_subscription"]["lock_helper"]))
        lock, record = lock_helper.acquire_lock()
        lease_id = "edt-glm-subscription-" + uuid.uuid4().hex
        acceptance.write(lock, {**record, "job": lease_id})
        try:
            verify = verify_subscription_catalog if profile.get("subscription_tool_catalog") else execute_subscription
            outcome = acceptance.run(args.profile.resolve(strict=True), args.output.resolve(), prepare=prepare,
                                     verify=verify, provider_setup=configure_subscription)
        finally:
            try:
                scrub_subscription_bootstrap(profile, args.output.resolve())
            finally:
                lock_helper.release_lock(lock, lease_id)
    else:
        outcome = acceptance.run(args.profile.resolve(strict=True), args.output.resolve(), prepare=prepare, verify=execute)
    raise SystemExit(0 if outcome["status"] == "passed" else 1)

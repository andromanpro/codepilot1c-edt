"""Exercise subscribed Codex through the native EDT worker and its architect contract."""

import argparse
from datetime import datetime, timezone
import hashlib
import importlib.util
import ipaddress
import json
import os
from pathlib import Path
import subprocess
import sys
import threading
import time
import uuid


sys.path.insert(0, str(Path(__file__).resolve().parent))
module = importlib.util.spec_from_file_location("worker_model_acceptance", Path(__file__).with_name("run-worker-model-acceptance.py"))
fixture = importlib.util.module_from_spec(module)
module.loader.exec_module(fixture)
acceptance = fixture.acceptance
UNSUPPORTED_FLAGS = ("verify_parent_context", "verify_extension_delivery", "change_delivery_source",
                     "verify_delivery_identity", "verify_pinned_delivery", "verify_worker_evidence",
                     "verify_controlled_delivery")
SAMPLING_LIMIT = ("Owned TCP sockets sampled every 50 ms. Short connections may be missed. "
                  "Proxy presence during each turn and absence of observed direct sockets are checked. "
                  "HTTP request count and cancellation token increment remain unknown.")


def stamp():
    return {"utc": datetime.now(timezone.utc).isoformat(), "unix_s": time.time(),
            "monotonic_ns": time.monotonic_ns()}


def validate_profile(profile):
    unsupported = [name for name in UNSUPPORTED_FLAGS if profile.get(name)]
    acceptance.require(not unsupported, "transport-only driver does not implement " + ", ".join(unsupported))
    acceptance.require(bool(profile.get("package_gate")), "exact package gate required")


def frozen_inputs(profile_file, profile):
    """Capture public harness inputs and CLI identity, leaving the auth root unread."""
    paths = {Path(__file__).resolve(), Path(fixture.__file__).resolve(), Path(acceptance.__file__).resolve(),
             profile_file, Path(profile["plan"]), Path(profile["package_gate"]),
             Path(profile["mock_provider"]), Path(profile["http_helper"]), Path(profile["lifecycle_helper"]),
             Path(__file__).with_name("tests") / "test_worker_codex_acceptance.py"}
    tools = Path(__file__).resolve().parent
    for imported in list(sys.modules.values()):
        location = getattr(imported, "__file__", None)
        if location and Path(location).suffix == ".py" and Path(location).resolve().is_relative_to(tools):
            paths.add(Path(location).resolve())
    contents = {str(path.resolve(strict=True)): path.read_bytes() for path in sorted(paths)}
    acceptance.require(json.loads(contents[str(profile_file.resolve())]) == profile,
                       "frozen profile matches the selected execution settings")
    executable = Path(profile["codex_subscription"]["executable"]).resolve(strict=True)
    checksum = acceptance.sha(executable)
    version = subprocess.run([str(executable), "--version"], capture_output=True, text=True,
                             encoding="utf-8", check=True, timeout=15,
                             creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).stdout.strip()
    acceptance.require(bool(version) and acceptance.sha(executable) == checksum, "stable CLI identity available")
    manifest = {"captured": stamp(), "files": {name: hashlib.sha256(data).hexdigest()
                for name, data in contents.items()}, "cli": {"path": str(executable), "sha256": checksum,
                "version": version}, "credential_files_read": False}
    return manifest, contents


def stage_inputs(output, manifest, contents):
    directory = output / "inputs"
    directory.mkdir()
    snapshots = {}
    for index, (name, data) in enumerate(contents.items()):
        destination = directory / (str(index).zfill(3) + "-" + Path(name).name)
        destination.write_bytes(data)
        snapshots[name] = str(destination.relative_to(output))
    manifest["snapshots"] = snapshots
    acceptance.write(output / "frozen-inputs.json", manifest)


def verify_inputs(output, manifest):
    for name, digest in manifest["files"].items():
        acceptance.require(acceptance.sha(Path(name)) == digest, "harness input unchanged: " + name)
        acceptance.require(acceptance.sha(output / manifest["snapshots"][name]) == digest,
                           "frozen input unchanged: " + name)
    acceptance.require(acceptance.sha(Path(manifest["cli"]["path"])) == manifest["cli"]["sha256"],
                       "Codex CLI unchanged through the run")


def attempt_directory(output, job_id):
    matches = list((output / "providers/codex-attempts").glob(job_id + "-*"))
    acceptance.require(len(matches) == 1, "one owned model directory per attempt")
    return matches[0]


def read_events(directory):
    return [json.loads(line) for line in (directory / "codex-events.ndjson").read_text(encoding="utf-8").splitlines()]


def process_identities(output):
    root = output / "providers/codex-attempts"
    return [{**json.loads(path.read_text(encoding="utf-8")), "receipt": str(path)}
            for path in sorted(root.glob("*/**/codex-process.json"))]


def created_seconds(identity):
    return datetime.fromisoformat(identity["started_utc"].replace("Z", "+00:00")).timestamp()


def same_process(observation, identity):
    return (observation.get("pid") == identity["pid"]
            and abs(observation.get("process_created", 0) - created_seconds(identity)) < 0.01)


def stopped_processes(identities, timeout=10):
    import psutil
    deadline = time.monotonic() + timeout
    while True:
        states = []
        for identity in identities:
            try:
                process = psutil.Process(identity["pid"])
                reused = abs(process.create_time() - created_seconds(identity)) >= 0.01
                states.append({**identity, "stopped": reused, "pid_reused": reused})
            except psutil.NoSuchProcess:
                states.append({**identity, "stopped": True, "pid_reused": False})
        if all(item["stopped"] for item in states) or time.monotonic() >= deadline:
            acceptance.require(all(item["stopped"] for item in states), "every owned Codex process stopped")
            return states
        time.sleep(0.05)


def turn_interval(events, session):
    boundaries = []
    positions = []
    for method in ("turn/started", "turn/completed"):
        matches = [event for event in events if event.get("method") == method]
        acceptance.require(len(matches) == 1, "one " + method + " event per owned turn")
        event = matches[0]
        positions.append(events.index(event))
        parameters = event["params"]
        turn = parameters.get("turn", {})
        acceptance.require(parameters.get("threadId") == session["thread_id"]
                           and parameters.get("turnId", turn.get("id")) == session["turn_id"],
                           "turn event belongs to the observed model session")
        boundaries.append(datetime.fromisoformat(event["host_observed_utc"].replace("Z", "+00:00")).timestamp())
    acceptance.require(positions[0] < positions[1] and boundaries[0] <= boundaries[1], "turn receipts and timestamps are ordered")
    acceptance.require(matches[0]["params"]["turn"]["status"] == session["terminal_status"],
                       "independent terminal event matches provider verification")
    return boundaries


def verify_route(events, session, identity, observations, phase):
    start, end = turn_interval(events, session)
    acceptance.require(phase["started"]["unix_s"] <= start <= end <= phase["finished"]["unix_s"],
                       "turn is inside the recorded driver phase")
    samples = [item for item in observations if same_process(item, identity)]
    acceptance.require(not any("error_type" in item for item in observations), "network observer completed")
    acceptance.require(all(ipaddress.ip_address(item["remote_address"]).is_loopback for item in observations),
                       "no direct non-loopback TCP observed from owned Codex descendants")
    acceptance.require(any(start <= item["observed_unix_s"] <= end
                           and item["remote_address"] == "127.0.0.1" and item["remote_port"] == 10809
                           and item["status"] == "ESTABLISHED" for item in samples),
                       "owned model observed connected to proxy within inference interval")
    return {"turn_started_unix_s": start, "turn_completed_unix_s": end, "sample_count": len(samples),
            "sampling_limit": SAMPLING_LIMIT}


def assigned_path(raw, project, relative):
    if not isinstance(raw, str):
        return False
    portable = raw.replace("\\", "/")
    if portable.startswith(project.name + "/"):
        portable = portable[len(project.name) + 1:]
    return (project / portable).resolve() == (project / relative).resolve()


def delivered_tool(events, call_index):
    call = events[call_index]
    identifier = call["params"]["callId"]
    results = [(index, event) for index, event in enumerate(events) if event.get("method") == "host/toolResult"
               and event.get("callId") == identifier]
    sent = [index for index, event in enumerate(events) if event.get("method") == "host/toolResultQueued"
            and event.get("callId") == identifier]
    acceptance.require(len(results) == len(sent) == 1 and call_index < results[0][0] < sent[0],
                       "successful tool result queued once after its call")
    result = results[0][1]["result"]
    acceptance.require(result.get("ok") is True, "native tool succeeded")
    acknowledgements = [(index, event) for index, event in enumerate(events)
                        if event.get("method") == "item/completed"
                        and event.get("params", {}).get("item", {}).get("type") == "dynamicToolCall"
                        and event["params"]["item"].get("id") == identifier]
    acceptance.require(len(acknowledgements) == 1 and sent[0] < acknowledgements[0][0],
                       "server acknowledged the delivered native tool result")
    acknowledgement = acknowledgements[0][1]["params"]
    item = acknowledgement["item"]
    acceptance.require(acknowledgement.get("threadId") == call["params"]["threadId"]
                       and acknowledgement.get("turnId") == call["params"]["turnId"]
                       and item.get("tool") == call["params"]["tool"]
                       and item.get("success") is True and item.get("status") == "completed",
                       "acknowledged successful tool has exact session and call identity")
    content = item.get("contentItems", [])
    acceptance.require(len(content) == 1 and content[0].get("type") == "inputText"
                       and json.loads(content[0]["text"]) == result, "server received the complete native result")
    return acknowledgements[0][0], result


def read_delivery(events, project, relative, expected, after=-1):
    calls = [index for index, event in enumerate(events) if index > after
             and event.get("method") == "item/tool/call" and event["params"].get("tool") == "read_file"
             and assigned_path(event["params"].get("arguments", {}).get("path"), project, relative)]
    acceptance.require(bool(calls), "native reading of assigned " + relative + " requested")
    for index in calls:
        sent, result = delivered_tool(events, index)
        try:
            acceptance.verify_read(result, expected)
            return sent
        except RuntimeError:
            continue
    raise RuntimeError("Acceptance criterion failed: complete assigned source delivered to Codex")


def verify_readback(events, project):
    writes = [index for index, event in enumerate(events) if event.get("method") == "item/tool/call"
              and event["params"].get("tool") == "write_file"
              and assigned_path(event["params"].get("arguments", {}).get("path"), project, fixture.CONTINUATION_PATH)
              and event["params"]["arguments"].get("content") == fixture.CONTINUATION_EXPECTED]
    acceptance.require(bool(writes), "exact approved target written through native tool")
    write_sent, _ = delivered_tool(events, writes[-1])
    read_sent = read_delivery(events, project, fixture.CONTINUATION_PATH, fixture.CONTINUATION_EXPECTED, write_sent)
    acceptance.require(any(index > read_sent and event.get("method") == "turn/completed"
                           for index, event in enumerate(events)), "model turn completed after receiving readback")
    return {"write_delivered_index": write_sent, "readback_delivered_index": read_sent}


def verify_usage_snapshot(events, session):
    latest = None
    invalid = False
    for event in events:
        if event.get("method") != "thread/tokenUsage/updated":
            continue
        parameters = event["params"]
        acceptance.require(parameters.get("threadId") == session["thread_id"]
                           and parameters.get("turnId") == session["turn_id"], "usage event has exact session identity")
        try:
            total = parameters["tokenUsage"]["total"]
            values = [acceptance.Decimal(str(total[key])) for key in ("inputTokens", "outputTokens", "totalTokens")]
            if not all(value.is_finite() and 0 <= value <= 2**63 - 1 and value == value.to_integral_value() for value in values):
                raise ValueError("Invalid cumulative token counters")
            if values[0] + values[1] != values[2]:
                raise ValueError("Inconsistent cumulative token counters")
            latest = total
        except (KeyError, TypeError, ValueError, ArithmeticError):
            invalid = True
    status = "invalid" if invalid else "unavailable" if latest is None else "reported_at_close"
    acceptance.require(session["usage_status"] == status and session.get("reported_usage") == latest,
                       "attempt-level usage snapshot agrees with primary cumulative events")


def verify_attempt(output, attempt, observations, phase, expected_terminal):
    info = attempt["result"]["execution_info"]
    acceptance.require(info["provider_source"] == "codex-app-server" and info["network_route"] == "system-proxy",
                       "assigned native Codex transport and proxy route")
    acceptance.require(info["accounting_scope"] == "app_server_worker_handoffs"
                       and info["http_request_count_status"] == "unavailable", "truthful logical handoff accounting scope")
    acceptance.require(attempt["metrics"]["durations_complete"], "Codex handoffs settled")
    session = attempt["result"]["verification"]["model_session"]
    acceptance.require(session["terminal_status"] == expected_terminal, "provider session reached expected terminal state")
    acceptance.require(session["requested_model"] == info["model"]
                       and session["usage_status"] in {"reported_at_close", "unavailable", "invalid"}
                       and session["http_request_count_status"] == "unavailable", "explicit attempt-level accounting availability")
    directory = attempt_directory(output, attempt["job_id"])
    identity = json.loads((directory / "codex-process.json").read_text(encoding="utf-8"))
    events = read_events(directory)
    verify_usage_snapshot(events, session)
    route = verify_route(events, session, identity, observations, phase)
    return {"job_id": attempt["job_id"], "model_session": session, "route": route,
            "events_sha256": acceptance.sha(directory / "codex-events.ndjson")}, events


def private_output(profile, output):
    settings = profile["codex_subscription"]
    root = Path(settings["private_output_root"]).resolve(strict=True)
    acceptance.require(output.resolve().is_relative_to(root) and output.resolve() != root,
                       "Codex subscription validation requires an owned private output")
    return settings


def configure(profile, output):
    settings = private_output(profile, output)
    executable = Path(settings["executable"]).resolve(strict=True)
    authentication = Path(settings["codex_home"]).resolve(strict=True)
    acceptance.require(executable.is_file() and authentication.is_dir(), "Codex executable and existing auth root available")
    acceptance.require(settings["proxy_uri"] == "http://127.0.0.1:10809", "selected system proxy required")
    manifest_file = output / "providers/providers.json"
    manifest = json.loads(manifest_file.read_text(encoding="utf-8"))
    manifest["providers"]["codex-subscription"] = {
        "provider_source": "codex-app-server", "executable": str(executable), "codex_home": str(authentication),
        "models": [settings["model"]], "network_route": "system-proxy", "proxy_uri": settings["proxy_uri"],
        "reasoning_effort": "low"}
    acceptance.write(manifest_file, manifest)


def monitor(edt_pid, executable, stop, observations):
    import psutil
    try:
        expected = os.path.normcase(os.path.realpath(str(executable)))
        parent = psutil.Process(edt_pid)
    except (psutil.Error, OSError) as error:
        observations.append({"error_type": type(error).__name__})
        return
    while not stop.wait(0.05):
        try:
            for child in parent.children(recursive=True):
                try:
                    if os.path.normcase(os.path.realpath(child.exe())) != expected:
                        continue
                    for connection in child.net_connections(kind="tcp"):
                        if not connection.raddr:
                            continue
                        observed = stamp()
                        observations.append({"pid": child.pid, "process_created": child.create_time(),
                            "remote_address": connection.raddr.ip, "remote_port": connection.raddr.port,
                            "status": connection.status, "observed_unix_s": observed["unix_s"],
                            "observed_utc": observed["utc"], "observed_monotonic_ns": observed["monotonic_ns"]})
                except psutil.NoSuchProcess:
                    continue
        except (psutil.NoSuchProcess, psutil.AccessDenied, OSError) as error:
            observations.append({"error_type": type(error).__name__})
            return


def await_started_proxy(output, job_id, observations, timeout=30):
    """Cancel only after an actual inference-interval socket sample exists."""
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        directories = list((output / "providers/codex-attempts").glob(job_id + "-*"))
        if directories and (directories[0] / "codex-events.ndjson").is_file():
            try:
                events = read_events(directories[0])
                started = next((event for event in events if event.get("method") == "turn/started"), None)
                if started is not None:
                    identity = json.loads((directories[0] / "codex-process.json").read_text(encoding="utf-8"))
                    beginning = datetime.fromisoformat(started["host_observed_utc"].replace("Z", "+00:00")).timestamp()
                    if any(same_process(item, identity) and item["observed_unix_s"] >= beginning
                           and item["remote_address"] == "127.0.0.1" and item["remote_port"] == 10809
                           and item["status"] == "ESTABLISHED" for item in observations):
                        acceptance.require(not any(event.get("method") == "turn/completed" for event in events),
                                           "owned turn remains active before cancellation")
                        return
            except json.JSONDecodeError:
                pass  # The last receipt line may still be written by the running owner.
        time.sleep(0.02)
    raise TimeoutError("Actual Codex turn and in-turn proxy connection were not observed before cancellation")


def audit_cancellation(worker, output, project, preserved, cancelled):
    acceptance.require(cancelled["status"] == "CANCELLED", "native Codex cancellation reached terminal state")
    acceptance.require(all(acceptance.sha(project / path) == digest for path, digest in preserved.items()),
                       "cancellation preserved the complete assigned sources")
    identities = process_identities(output)
    acceptance.require(len(identities) == 6, "three model and three configuration-probe processes recorded")
    states = stopped_processes(identities)
    evidence = output / "codex-provider/cancellation-verification.json"
    acceptance.write(evidence, {"captured": stamp(), "job_id": cancelled["job_id"],
                     "sources": preserved, "processes": states, "worker_metrics": cancelled["metrics"]})
    return worker({"action": "audit", "job_id": cancelled["job_id"],
                   "audit": {"verdict": "rejected", "artifact_sha256": acceptance.sha(evidence),
                             "elapsed_ms": 0, "state_verified": True}})


def execute(worker, request, terminal, output, profile):
    settings = private_output(profile, output)
    directory = output / "codex-provider"
    directory.mkdir()
    project = output / "projects" / profile["project_name"]
    record = {"status": "starting", "captured_utc": datetime.now(timezone.utc).isoformat(),
              "model": settings["model"], "billing": "existing_chatgpt_subscription", "reasoning_effort": "low",
              "network_route": "system-proxy", "sampling_limit": SAMPLING_LIMIT, "phases": {},
              "accounting_scope": "app_server_worker_handoffs", "http_request_count": None,
              "cancellation_token_increment_status": "unavailable",
              "scope": "Transport-only native worker: synthetic architect contradiction, exact write/readback and cancellation"}
    acceptance.write(directory / "result.json", record)
    observations = []
    stop = threading.Event()
    pid = json.loads((output / "result.json").read_text(encoding="utf-8"))["edt_pid"]
    observer = threading.Thread(target=monitor, args=(pid, Path(settings["executable"]).resolve(strict=True), stop, observations))
    library_before = (project / fixture.LIBRARY_PATH).read_bytes()
    record["library_sha256_before"] = hashlib.sha256(library_before).hexdigest()
    observer.start()
    try:
        specification = {"request_id": "codex-context-" + uuid.uuid4().hex,
            "task": "Read the assigned target and SyntheticLibrary using read_file. Verify the requested "
                    "RecalculateInvoice API. If absent, use ask_architect with evidence before changing any files.",
            "project_path": str(project), "profile": "code", "provider_id": "codex-subscription", "model": settings["model"],
            "assignment": fixture.assignment(project, fixture.CONTINUATION_PATH),
            "allowed_tools": ["read_file", "write_file", "ask_architect"],
            "input_files": [fixture.CONTINUATION_PATH, fixture.LIBRARY_PATH, "worker-context.json"],
            "max_steps": 12, "timeout_ms": 300000, "experiment_arm": "edt_hosted_codex_subscription", "attempt": 1}
        acceptance.write(directory / "specification.json", specification)
        phases = record["phases"]
        phases["question"] = {"started": stamp()}
        submitted = worker({"action": "submit", "specification": specification})
        waiting = terminal(submitted["job_id"])
        phases["question"]["finished"] = stamp()
        acceptance.write(directory / "worker-result.json", waiting)
        acceptance.require(waiting["status"] == "WAITING_ARCHITECT", "Codex returned the actual source contradiction to the architect")
        acceptance.require("RecalculateInvoice" in json.dumps(waiting["result"]["question"]), "Codex identified the conflicting API")
        acceptance.require((project / fixture.LIBRARY_PATH).read_bytes() == library_before, "library bytes preserved before clarification")
        phases["continuation"] = {"started": stamp()}
        completed = fixture.continue_after_architect(worker, terminal, project, specification, waiting, directory)
        phases["continuation"]["finished"] = stamp()
        acceptance.require((project / fixture.LIBRARY_PATH).read_bytes() == library_before, "read-only library bytes preserved")
        record["attempt_verification"] = {}
        for phase, attempt, expected in [("question", waiting, "interrupted"), ("continuation", completed, "completed")]:
            acceptance.require(attempt["result"]["execution_info"]["model"] == settings["model"], "assigned Codex model")
            verification, events = verify_attempt(output, attempt, observations, phases[phase], expected)
            record["attempt_verification"][phase] = verification
            if phase == "question":
                library_delivered = read_delivery(events, project, fixture.LIBRARY_PATH, library_before.decode("utf-8"))
                acceptance.require(any(index > library_delivered and event.get("method") == "item/tool/call"
                                       and event["params"].get("tool") == "ask_architect"
                                       for index, event in enumerate(events)), "architect question follows received library evidence")
            else:
                verification["readback"] = verify_readback(events, project)
        preserved = {path: acceptance.sha(project / path) for path in specification["input_files"]}
        cancel_specification = {**specification, "request_id": "codex-cancel-" + uuid.uuid4().hex,
                                "assignment": fixture.assignment(project, fixture.CONTINUATION_PATH)}
        acceptance.write(directory / "cancel-specification.json", cancel_specification)
        phases["cancellation"] = {"started": stamp()}
        cancelled_job = worker({"action": "submit", "specification": cancel_specification})["job_id"]
        await_started_proxy(output, cancelled_job, observations)
        phases["cancellation"]["cancel_requested"] = stamp()
        worker({"action": "cancel", "job_id": cancelled_job})
        cancelled = terminal(cancelled_job)
        phases["cancellation"]["finished"] = stamp()
        acceptance.write(directory / "cancel-result.json", cancelled)
        verification, _ = verify_attempt(output, cancelled, observations, phases["cancellation"], "interrupted")
        acceptance.require(cancelled["result"]["execution_info"]["model"] == settings["model"], "cancelled Codex model")
        record["attempt_verification"]["cancellation"] = verification
        record["cancellation_audit"] = audit_cancellation(worker, output, project, preserved, cancelled)
        record.update(status="passed", question_job=waiting["job_id"], continuation_job=completed["job_id"],
                      question_metrics=waiting["metrics"], continuation_metrics=completed["metrics"],
                      cancellation_job=cancelled_job, cancellation_metrics=cancelled["metrics"])
    except Exception as error:
        record.update(status="failed", error_type=type(error).__name__, error=str(error))
        raise
    finally:
        stop.set()
        observer.join()
        record["network_observations"] = observations
        library = project / fixture.LIBRARY_PATH
        record["library_sha256_after"] = acceptance.sha(library) if library.is_file() else None
        acceptance.write(directory / "result.json", record)
    return record


def finalize(output, outcome, manifest):
    """Reconcile evidence after shared acceptance has stopped the owned EDT."""
    closure = {"status": "failed", "captured": stamp(), "scope": "Native Codex transport-only acceptance",
               "sampling_limit": SAMPLING_LIMIT, "http_request_count": None,
               "cancellation_token_increment_status": "unavailable", "persistence_checks": []}
    errors = []
    try:
        identities = process_identities(output)
        closure["processes"] = stopped_processes(identities)
        closure["all_owned_processes_stopped"] = True
        closure["process_identities_recorded"] = len(identities)
        if outcome.get("status") == "passed":
            acceptance.require(len(identities) == 6, "all three model/probe process pairs recorded")
            directory = output / "codex-provider"
            for phase, name in [("question", "worker-result.json"), ("continuation", "continuation-result.json"),
                                ("cancellation", "cancel-result.json")]:
                observed = json.loads((directory / name).read_text(encoding="utf-8"))
                model_directory = attempt_directory(output, observed["job_id"])
                acceptance.require((model_directory / "codex-process.json").is_file()
                                   and (model_directory / "configuration-probe/codex-process.json").is_file(),
                                   "each observed job owns a model and configuration-probe identity")
                path = output / "workspace/.metadata/.plugins/com.codepilot1c.core/worker" / (observed["job_id"] + ".json")
                persisted = json.loads(path.read_text(encoding="utf-8"))
                acceptance.require(persisted["job_id"] == observed["job_id"] and persisted["status"] == observed["status"],
                                   "persisted Codex job identity and status")
                acceptance.require(persisted["metrics"] == observed["metrics"], "persisted Codex metrics equal final observation")
                acceptance.require(persisted["result"]["verification"]["model_session"] ==
                                   observed["result"]["verification"]["model_session"], "persisted final model session")
                closure["persistence_checks"].append({"phase": phase, "job_id": observed["job_id"],
                                                      "path": str(path), "sha256": acceptance.sha(path),
                                                      "observed_sha256": acceptance.sha(directory / name)})
            closure["provider_result_sha256"] = acceptance.sha(directory / "result.json")
            closure["package_installation_sha256"] = acceptance.sha(output / "package-installation.json")
    except Exception as error:
        errors.append({"stage": "processes_and_persistence", "error_type": type(error).__name__, "error": str(error)})
    try:
        verify_inputs(output, manifest)
        closure["inputs_preserved"] = True
        closure["frozen_inputs_sha256"] = acceptance.sha(output / "frozen-inputs.json")
        closure["cli"] = manifest["cli"]
    except Exception as error:
        errors.append({"stage": "inputs", "error_type": type(error).__name__, "error": str(error)})
    closure["errors"] = errors
    if outcome.get("status") == "passed" and not errors:
        closure["status"] = "passed"
    else:
        outcome["status"] = "failed"
    acceptance.write(output / "codex-closure.json", closure)
    outcome["codex_closure"] = {"path": str(output / "codex-closure.json"), "sha256": acceptance.sha(output / "codex-closure.json")}
    acceptance.write(output / "result.json", outcome)
    return outcome


def run(profile_file, output):
    profile = json.loads(profile_file.read_text(encoding="utf-8"))
    validate_profile(profile)
    private_output(profile, output)
    acceptance.require(not output.exists(), "new owned Codex output directory required")
    manifest, contents = frozen_inputs(profile_file, profile)

    def setup(selected_profile, owned_output):
        acceptance.require(selected_profile == profile, "shared acceptance uses the frozen profile")
        stage_inputs(owned_output, manifest, contents)
        verify_inputs(owned_output, manifest)
        configure(selected_profile, owned_output)

    try:
        outcome = acceptance.run(profile_file, output, prepare=fixture.prepare, verify=execute, provider_setup=setup)
    except Exception as error:
        if not output.is_dir():
            raise
        result_file = output / "result.json"
        outcome = json.loads(result_file.read_text(encoding="utf-8")) if result_file.is_file() else {}
        outcome.update(status="failed", driver_failure={"error_type": type(error).__name__, "error": str(error)})
    outcome["provider_scope"] = {"base_protocol": "synthetic_fixture", "codex": "existing_chatgpt_subscription",
                                 "native_delivery": "separate_acceptance"}
    return finalize(output, outcome, manifest)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    result = run(args.profile.resolve(strict=True), args.output.resolve())
    print(json.dumps({"status": result["status"], "closure": result["codex_closure"]["path"]}), flush=True)
    raise SystemExit(0 if result["status"] == "passed" else 1)

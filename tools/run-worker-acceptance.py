"""Run a prepared headless EDT through its normal worker MCP API with a synthetic provider."""

import argparse
from datetime import datetime, timezone
from decimal import Decimal
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import time
from urllib.parse import urlparse
import urllib.error
import urllib.request
import uuid
from validation_process import sample_pid, validation_slot, wait_for_memory


def load(name, file):
    spec = importlib.util.spec_from_file_location(name, file)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def write(file, value):
    temporary = file.with_suffix(file.suffix + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    os.replace(temporary, file)


def sha(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def require(condition, criterion):
    if not condition:
        raise RuntimeError("Acceptance criterion failed: " + criterion)


def verify_read(result, expected):
    require(result.get("ok") is True, "read_file succeeded")
    lines = [match.group(1) for line in str(result.get("data", "")).splitlines()
             if (match := re.match(r"^\s*\d+ \| (.*)$", line))]
    require(lines == expected.splitlines(), "complete source content observed")


def cleanup_complete(result):
    return (result["input_preserved"] and result["workspace_shutdown_clean"]
            and result["provider_stop"].get("running") is False
            and not result["provider_stop"].get("requires_attention", False))


def startup_log_report(path):
    """Inspect framework startup before model tasks and their intentional negative cases."""
    raw = path.read_bytes()
    text = raw.decode("utf-8-sig")
    unexpected = []
    started = False
    count = 0
    for block in re.split(r"(?m)(?=^!ENTRY )", text):
        if not block.startswith("!ENTRY "):
            continue
        count += 1
        header = re.match(r"!ENTRY (\S+) (\d+) (\d+) (.+)", block)
        message = re.search(r"(?m)^!MESSAGE (.*)", block)
        if header is None or message is None:
            unexpected.append({"type": "malformed_entry", "header": block.splitlines()[0]})
            continue
        bundle, severity = header[1], int(header[2])
        if severity >= 4 or (severity == 2 and bundle == "org.eclipse.osgi"):
            unexpected.append({"bundle": bundle, "severity": severity, "time": header[4].strip(),
                               "message": message[1].strip(),
                               "causes": re.findall(r"(?m)^Caused by: (.*)", block),
                               "stack_summary": block.splitlines()[3:7]})
        if bundle == "com.codepilot1c.core" and "[McpHostHttpTransport] MCP host HTTP transport started" in message[1]:
            started = True
            break
    session = re.search(r"(?m)^!SESSION ", text) is not None
    return {"passed": session and started and not unexpected, "mcp_started": started, "session_recorded": session,
            "entries_checked": count, "unexpected_entries": unexpected,
            "path": str(path), "sha256": hashlib.sha256(raw).hexdigest(),
            "scope": "Framework errors and OSGi activation warnings before the first MCP HTTP start"}


def verify_replayed_accounting(metrics, responses):
    require(metrics["model_requests"] == metrics["model_settled_calls"] == len(responses), "accounting request count")
    require(metrics["usage_status"] == metrics["cost_status"] == "reported", "complete reported accounting")
    require(metrics["usage_reported_requests"] == metrics["cost_reported_requests"] == len(responses),
            "every replayed request has accounting")
    require(metrics["durations_complete"], "accounting durations complete")
    for field in ["prompt_tokens", "completion_tokens", "total_tokens"]:
        require(metrics["usage"][field] == sum(response["usage"][field] for response in responses),
                "replayed " + field)
    expected_cost = sum((Decimal(str(response["usage"]["cost"])) for response in responses), Decimal(0))
    require(Decimal(str(metrics["cost"])) == expected_cost, "replayed total cost")
    require(len(metrics["model_spans"]) == len(responses), "replayed model span count")
    for index, (span, response) in enumerate(zip(metrics["model_spans"], responses), 1):
        require(span["request_index"] == index, "replayed request index")
        require(span["generation_id"] == response["id"] and span["resolved_model"] == response["model"],
                "replayed generation and resolved model")
        require(span["usage_status"] == span["cost_status"] == "reported", "replayed request accounting available")
        for field in ["prompt_tokens", "completion_tokens", "total_tokens"]:
            require(span["usage"][field] == response["usage"][field], "replayed request " + field)
        require(span["finish_reason"] == response["finish_reason"], "replayed finish reason")
        require(span["status"] == "COMPLETED" and span["duration_complete"], "replayed request settled")
        require(Decimal(str(span["cost"])) == Decimal(str(response["usage"]["cost"])), "replayed request cost")
    return {"status": "passed", "model_requests": len(responses), "reported_cost": str(expected_cost),
            "source": "saved_response_replay", "paid_requests": 0}


def configure_fixture_provider(output, endpoint, model, source, *, request_timeout_ms=10000):
    require(source in {"runtime", "codepilot"}, "known fixture provider source")
    require(type(request_timeout_ms) is int and request_timeout_ms > 0, "positive fixture provider deadline")
    entry = {"models": [model], "network_route": "direct"}
    if source == "runtime":
        (output / "providers/fixture.properties").write_text(
            "provider.baseUri=" + endpoint + "\nprovider.model=" + model
            + "\nprovider.requestTimeoutMillis=" + str(request_timeout_ms) + "\n", encoding="utf-8")
        entry["configuration_file"] = "fixture.properties"
    else:
        entry["provider_source"] = "codepilot"
        configuration = {"id": "fixture", "name": "Synthetic worker provider", "type": "OPENAI_COMPATIBLE",
                         "baseUrl": endpoint, "apiKey": "synthetic-worker-fixture-key",
                         "model": "unchanged-stored-default", "maxTokens": 2048, "reasoningEffort": "medium",
                         "streamingEnabled": False, "customHeaders": {}}
        settings = output / "workspace/.metadata/.plugins/org.eclipse.core.runtime/.settings"
        settings.mkdir(parents=True, exist_ok=True)
        value = json.dumps([configuration], ensure_ascii=True).replace("\\", "\\\\")
        with (settings / "com.codepilot1c.core.prefs").open("x", encoding="ascii") as stream:
            stream.write("eclipse.preferences.version=1\nllm.providers=" + value + "\n")
    write(output / "providers/providers.json", {"schema_version": 1, "providers": {"fixture": entry}})


def port_free(port):
    with socket.socket() as connection:
        connection.settimeout(0.25)
        return connection.connect_ex(("127.0.0.1", port)) != 0


def wait_process_port(process, port, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if process.poll() is not None:
            raise RuntimeError("Owned process exited during startup")
        if not port_free(port):
            return
        time.sleep(0.25)
    raise TimeoutError("Owned process startup timed out")


def unwrap(response, *, allow_error=False):
    if "error" in response:
        raise RuntimeError("MCP protocol request failed")
    result = response.get("result", {})
    if result.get("isError") and not allow_error:
        raise RuntimeError("MCP tool request failed")
    if isinstance(result.get("structuredContent"), dict):
        return result["structuredContent"]
    for part in result.get("content", []):
        if part.get("type") == "text":
            text = part["text"]
            if text.startswith("Error: "):
                text = text[7:]
            try:
                return json.loads(text)
            except ValueError:
                pass
    if allow_error and result.get("isError"):
        raise RuntimeError("Expected a structured MCP tool failure")
    return result


def run(profile_file, output, prepare=None, verify=None, provider_setup=None):
    with validation_slot():
        return run_in_slot(profile_file, output, prepare, verify, provider_setup)


def limit_edt_command(command, limits=None):
    limits = {} if limits is None else limits
    if not isinstance(limits, dict) or set(limits) - {"heap_mb", "processors", "initial_heap_mb"}:
        raise ValueError("Only heap_mb, initial_heap_mb and processors are supported resource limits")
    heap = limits.get("heap_mb", 4096)
    processors = limits.get("processors", 2)
    if type(heap) is not int or not 1024 <= heap <= 32768:
        raise ValueError("heap_mb must be an integer from 1024 to 32768")
    if type(processors) is not int or not 1 <= processors <= 8:
        raise ValueError("processors must be an integer from 1 to 8")
    initial = limits.get("initial_heap_mb")
    if "initial_heap_mb" in limits and (type(initial) is not int or not 80 <= initial <= heap):
        raise ValueError("initial_heap_mb must be an integer from 80 through heap_mb")
    command = [value for value in command if not value.startswith(("-Xmx", "-XX:ActiveProcessorCount="))]
    if initial is not None:
        command = [value for value in command if not value.startswith("-Xms")]
        command.insert(1, f"-Xms{initial}m")
    return [command[0], f"-Xmx{heap}m", f"-XX:ActiveProcessorCount={processors}", *command[1:]]


def gc_logging_argument(output, cwd):
    relative = os.path.relpath(output / "gc.log", cwd).replace("\\", "/")
    return "-Xlog:gc*,safepoint:file=" + relative + ":time,uptime,level,tags"


def package_registry(registry, gate_file, output):
    """Bind a fresh fixture configuration to an exact verified package, leaving the shared stand intact."""
    import zipfile

    gate = json.loads(gate_file.read_text(encoding="utf-8"))
    archive = Path(gate["archive"])
    if gate.get("status") != "passed" or sha(archive) != gate["archive_sha256"]:
        raise ValueError("An unchanged verified package is required")
    version = gate["version"]
    expected = {"plugins/" + name + "_" + version + ".jar": name
                for name in ["com.codepilot1c.core", "com.codepilot1c.ui"]}
    if len(gate["bundles"]) != 2 or {item["path"] for item in gate["bundles"]} != set(expected):
        raise ValueError("Exact core and UI package identities required")
    versions = {name: version for name in expected.values()}
    dependencies = gate.get("dependency_bundles", [])
    for item in dependencies:
        name = item["symbolic_name"]
        if name in versions or item["path"] != "plugins/" + name + "_" + item["version"] + ".jar":
            raise ValueError("Invalid or duplicate target dependency registration")
        expected[item["path"]] = name
        versions[name] = item["version"]
    staged = {}
    with zipfile.ZipFile(archive) as package:
        for item in [*gate["bundles"], *dependencies]:
            content = package.read(item["path"])
            if hashlib.sha256(content).hexdigest() != item["sha256"]:
                raise ValueError("Packaged bundle hash mismatch")
            destination = output / "product-plugins" / Path(item["path"]).name
            destination.parent.mkdir(exist_ok=True)
            destination.write_bytes(content)
            staged[expected[item["path"]]] = destination
    records = []
    replaced = []
    for line in registry.splitlines():
        fields = line.split(",")
        if fields[0] in staged:
            if len(fields) != 5 or fields[0] in replaced:
                raise ValueError("Invalid or duplicate product bundle registration")
            replaced.append(fields[0])
            fields[1:3] = [versions[fields[0]], staged[fields[0]].as_uri()]
            line = ",".join(fields)
        records.append(line)
    if not {"com.codepilot1c.core", "com.codepilot1c.ui"}.issubset(replaced):
        raise ValueError("Both product bundle registrations are required")
    for name in sorted(set(staged) - set(replaced)):
        records.append(",".join([name, versions[name], staged[name].as_uri(), "4", "false"]))
    write(output / "package-installation.json", {"gate": str(gate_file), "gate_sha256": sha(gate_file),
          "archive_sha256": gate["archive_sha256"], "version": version,
          "bundles": {name: {"path": str(path), "sha256": sha(path)} for name, path in staged.items()}})
    return "\n".join(records) + "\n"


def versioned_assignment(assignment, project, *, context_file="worker-context.json",
                         context_revision="synthetic-context-1", context_version="synthetic-fixture-1"):
    """Attach frozen synthetic environment evidence without changing the caller's assignment."""
    read_files = list(assignment["read_files"])
    if context_file not in read_files:
        read_files.append(context_file)
    result = {**assignment, "schema_version": 2, "context_revision": context_revision,
              "read_files": read_files}
    result["context_sources"] = [{"id": "fixture-environment", "project": "task",
                                  "path": context_file, "version": context_version,
                                  "sha256": sha(project / context_file)}]
    result["context_evidence"] = {category: {"status": "applicable", "source_ids": ["fixture-environment"]}
                                  for category in ["configuration", "platform", "rules"]}
    result["context_evidence"]["bsp"] = {"status": "not_applicable", "source_ids": [], "reason": assignment["bsp"]}
    return result


def run_in_slot(profile_file, output, prepare=None, verify=None, provider_setup=None):
    if os.name != "nt":
        raise ValueError("This acceptance profile requires Windows")
    profile = json.loads(profile_file.read_text(encoding="utf-8"))
    assignment_schema = profile.get("assignment_schema", 1)
    if type(assignment_schema) is not int or assignment_schema not in {1, 2}:
        raise ValueError("assignment_schema must be 1 or 2")
    plan_file = Path(profile["plan"]).resolve(strict=True)
    stand = plan_file.parent
    plan = json.loads(plan_file.read_text(encoding="utf-8"))
    command = limit_edt_command(plan["command"], profile.get("resource_limits"))
    if profile.get("capture_gc", False):
        command.insert(1, gc_logging_argument(output, plan["cwd"]))
    heap_mb = int(next(value for value in command if value.startswith("-Xmx"))[4:-1])
    memory_admission = wait_for_memory((heap_mb + 4096) * 1024**2)
    endpoint = profile["mcp_endpoint"]
    parsed = urlparse(endpoint)
    provider_port = int(profile["provider_port"])
    if parsed.hostname != "127.0.0.1" or parsed.scheme != "http" or parsed.path != "/mcp":
        raise ValueError("Owned loopback MCP endpoint required")
    if not port_free(parsed.port) or not port_free(provider_port):
        raise RuntimeError("An acceptance port is already in use")
    if "-Djava.awt.headless=true" not in plan["command"] or "-console" not in plan["command"]:
        raise ValueError("Headless console ownership is required")
    if ("-application" not in plan["command"]
            or plan["command"][plan["command"].index("-application") + 1] != "com.codepilot1c.core.headless"):
        raise ValueError("The declared headless Eclipse application is required")
    project = (stand / "projects" / profile["project_name"]).resolve(strict=True)
    if not project.is_relative_to(stand.resolve()):
        raise ValueError("The synthetic project must belong to the owned stand")
    source = (project / profile["input_file"]).resolve(strict=True)
    if not source.is_relative_to(project):
        raise ValueError("The input must belong to the synthetic project")
    output.mkdir(parents=True, exist_ok=False)
    shared_source = source
    shared_before = sha(shared_source)
    helper = load("acceptance_http", Path(profile["http_helper"]))
    mock_file = Path(profile["mock_provider"]).resolve(strict=True)
    sys.path.insert(0, str(mock_file.parent))
    mock = load("acceptance_mock", mock_file)
    shared_project = project
    project = output / "projects" / profile["project_name"]
    shutil.copytree(shared_project, project)
    source = project / profile["input_file"]
    source.write_text(mock.INITIAL_SOURCE, encoding="utf-8", newline="\n")
    write(project / "worker-context.json", {"configuration": "Synthetic WorkerPilot filesystem project",
          "platform": "EDT 2026.2.2 with Java25; this protocol fixture does not execute BSL",
          "rules": "Preserve the exported entry point and ask before dependent changes"})
    require(mock.INITIAL_SOURCE != mock.EXPECTED_SOURCE, "dependent edit differs from initial source")
    before = sha(source)
    additional_projects = prepare(stand, output) if prepare is not None else []
    lifecycle = load("acceptance_lifecycle", Path(profile["lifecycle_helper"]))
    providers = output / "providers"
    providers.mkdir()
    provider_arguments = []
    if profile.get("accounting_fixtures"):
        fixture = Path(profile["accounting_fixtures"]).resolve(strict=True)
        shutil.copyfile(fixture, output / "accounting-fixtures.json")
        provider_arguments = ["--accounting-fixtures", str(output / "accounting-fixtures.json")]
    if profile.get("verify_worker_progress", False):
        provider_arguments.extend(["--delay-ms", "700"])
    configure_fixture_provider(output, "http://127.0.0.1:" + str(provider_port) + "/v1", mock.MODEL,
                               profile.get("worker_provider_source", "runtime"))
    if provider_setup is not None:
        provider_setup(profile, output)
    configuration = output / "configuration"
    registry = configuration / "org.eclipse.equinox.simpleconfigurator/bundles.info"
    registry.parent.mkdir(parents=True)
    configuration_text = (stand / "configuration/config.ini").read_text(encoding="utf-8-sig")
    config_overrides = {"org.eclipse.equinox.simpleconfigurator.configUrl": registry.as_uri(),
                        "osgi.instance.area.default": (output / "workspace").as_uri(),
                        "eclipse.p2.data.area": (output / "p2").as_uri()}
    configuration_lines = []
    for line in configuration_text.splitlines():
        key = line.partition("=")[0]
        configuration_lines.append(key + "=" + config_overrides[key] if key in config_overrides else line)
    (configuration / "config.ini").write_text("\n".join(configuration_lines) + "\n", encoding="utf-8")
    original = (stand / "configuration/org.eclipse.equinox.simpleconfigurator/bundles.info").read_text(encoding="utf-8-sig")
    private_registry = "\n".join(line for line in original.splitlines()
                                 if not line.startswith("local.edt.ui.acceptance,")) + "\n"
    if profile.get("package_gate"):
        private_registry = package_registry(private_registry, Path(profile["package_gate"]).resolve(strict=True), output)
    registry.write_text(private_registry, encoding="utf-8")
    command[command.index("-configuration") + 1] = str(configuration)
    command[command.index("-data") + 1] = str(output / "workspace")
    home = output / "home"
    security = output / "security"
    temporary = output / "tmp"
    for directory in [home, security, temporary, output / "p2"]:
        directory.mkdir(exist_ok=True)
    password = security / "keyring-password"
    password.write_text(uuid.uuid4().hex, encoding="ascii")
    command[command.index("-eclipse.keyring") + 1] = str(security / "secure_storage")
    command[command.index("-eclipse.password") + 1] = str(password)
    private_properties = {"codepilot.mcp.host.http.port": str(parsed.port),
                          "user.home": str(home), "osgi.user.area": (home / "user").as_uri(),
                          "java.io.tmpdir": str(temporary),
                          "codepilot.worker.projectRoot": str(output / "projects"),
                          "codepilot.instance.registryDir": str(output / "instance-registry")}
    if profile.get("subscription_tool_catalog"):
        private_properties["codepilot.mcp.host.llm.enabled"] = "true"
    for key, value in private_properties.items():
        command = [argument for argument in command if not argument.startswith("-D" + key + "=")]
        command.insert(1, "-D" + key + "=" + value)
    command = ["-Dcodepilot.mcp.host.policy.sessionProfile=" if value.startswith("-Dcodepilot.mcp.host.policy.sessionProfile=")
               else "-Dcodepilot.mcp.host.auth.mode=BEARER_ONLY" if value.startswith("-Dcodepilot.mcp.host.auth.mode=")
               else "-Dcodepilot1c.workspace.importProjects=" + os.pathsep.join(str(path) for path in [project, *additional_projects]) if value.startswith("-Dcodepilot1c.workspace.importProjects=")
               else value for value in command]
    command.insert(1, "-Dcodepilot.worker.providersDirectory=" + str(providers))
    fixture_token = uuid.uuid4().hex + uuid.uuid4().hex
    command.insert(1, "-Dcodepilot.mcp.host.http.bearerToken=" + fixture_token)
    authorization = "Bearer " + fixture_token

    def request_llm(payload=None):
        suffix = "capabilities" if payload is None else "chat"
        target = endpoint.removesuffix("/mcp") + "/llm/v1/" + suffix
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8") if payload is not None else None
        request = urllib.request.Request(target, data=body, headers={
            "Authorization": authorization, "Content-Type": "application/json",
            "Accept": "application/json, text/event-stream"})
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        try:
            response = opener.open(request, timeout=120)
        except urllib.error.HTTPError as failure:
            response = failure
        with response:
            return response.status, response.read()
    environment_overrides = {**plan["environment_overrides"], "PYTHONUTF8": "1", "HOME": str(home),
                             "USERPROFILE": str(home), "APPDATA": str(home / "AppData/Roaming"),
                             "LOCALAPPDATA": str(home / "AppData/Local"), "TEMP": str(temporary),
                             "TMP": str(temporary)}
    write(output / "effective-plan.json", {"command": [value.replace(fixture_token, "<fixture-token>")
                                                       for value in command],
                                           "memory_admission": memory_admission,
                                           "environment_overrides": environment_overrides,
                                           "cwd": plan["cwd"]})
    trace = []
    trace_directory = output / "mcp"
    trace_directory.mkdir()
    session = None
    sequence = 0
    result = {"status": "starting", "computer_use": False, "synthetic_model": True,
              "python": {"version": sys.version, "executable": sys.executable, "optimize": sys.flags.optimize},
              "scenario": "forced_synthetic_architect_handoff",
              "profile": str(profile_file), "plan_sha256": sha(plan_file), "input_sha256_before": before,
              "shared_source": str(shared_source), "shared_source_sha256_before": shared_before,
              "private_project": str(project), "initial_source": mock.INITIAL_SOURCE,
              "forbidden_edit_content": mock.EXPECTED_SOURCE,
              "output": str(output), "started_utc": datetime.now(timezone.utc).isoformat()}
    if profile.get("accounting_fixtures"):
        result["accounting_source"] = "saved_response_replay"
        result["accounting_fixtures_sha256"] = sha(output / "accounting-fixtures.json")
    write(output / "result.json", result)
    edt = provider = None

    def request(method, parameters):
        nonlocal sequence, session
        sequence += 1
        payload = {"jsonrpc": "2.0", "id": sequence, "method": method, "params": parameters}
        beginning = time.perf_counter_ns()
        event = trace_directory / (str(sequence).zfill(4) + ".json")
        record = {"request": payload}
        entry = {"id": sequence, "method": method, "file": str(event),
                 "tool_name": parameters.get("name"), "action": parameters.get("arguments", {}).get("action")}
        try:
            response, updated = helper._post(endpoint, payload, authorization, 30, session)
            session = updated or session
            record["response"] = response
            if "error" in response:
                raise RuntimeError("MCP protocol request failed")
            return response
        except Exception as failure:
            record["error_type"] = entry["error_type"] = type(failure).__name__
            raise
        finally:
            entry["duration_ms"] = (time.perf_counter_ns() - beginning) / 1_000_000
            write(event, record)
            trace.append(entry)
            write(output / "mcp-trace.json", trace)

    def worker(arguments):
        return unwrap(request("tools/call", {"name": "agent_worker", "arguments": arguments}))

    def initialize():
        request("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                              "clientInfo": {"name": "worker-acceptance", "version": "1"}})
        helper._post(endpoint, {"jsonrpc": "2.0", "method": "notifications/initialized"}, authorization, 30, session)

    def terminal(job):
        deadline = time.monotonic() + profile.get("worker_timeout_seconds", 60)
        delay = 0.05
        while time.monotonic() < deadline:
            value = worker({"action": "status", "job_id": job})
            if profile.get("verify_worker_progress", False):
                stages = result.setdefault("observed_job_progress", {}).setdefault(job, [])
                snapshot = value["progress"]
                if not stages or stages[-1] != snapshot:
                    stages.append(snapshot)
            if value["status"] in {"WAITING_ARCHITECT", "COMPLETED", "FAILED", "CANCELLED", "TIMED_OUT", "INTERRUPTED"}:
                return worker({"action": "result", "job_id": job})
            time.sleep(delay)
            delay = min(0.5, delay * 1.5)
        raise TimeoutError("Worker attempt timed out")

    try:
        with (output / "provider-stdout.log").open("wb") as stdout, (output / "provider-stderr.log").open("wb") as stderr:
            provider = subprocess.Popen([sys.executable, str(mock_file), "--port", str(provider_port),
                                         "--log", str(output / "provider.jsonl"), "--capture-requests", *provider_arguments],
                                        stdout=stdout, stderr=stderr, creationflags=subprocess.CREATE_NO_WINDOW)
        wait_process_port(provider, provider_port, 15)
        environment = {**os.environ, **environment_overrides}
        beginning = time.perf_counter_ns()
        with (output / "edt-stdout.log").open("wb") as stdout, (output / "edt-stderr.log").open("wb") as stderr:
            edt = subprocess.Popen(command, cwd=plan["cwd"], env=environment, stdin=subprocess.PIPE,
                                   stdout=stdout, stderr=stderr,
                                   creationflags=subprocess.CREATE_NO_WINDOW | subprocess.BELOW_NORMAL_PRIORITY_CLASS)
        result.update(status="running", edt_pid=edt.pid, provider_pid=provider.pid)
        write(output / "result.json", result)
        print(json.dumps({"edt_pid": edt.pid, "output": str(output)}), flush=True)
        wait_process_port(edt, parsed.port, 240)
        negative_auth = []
        for rejected_authorization in [None, "Bearer invalid-fixture-token"]:
            rejected, _ = helper._post(endpoint, {"jsonrpc": "2.0", "id": 0, "method": "initialize",
                                                  "params": {}}, rejected_authorization, 30)
            require(rejected.get("error") == "unauthorized", "missing or invalid bearer rejected")
            negative_auth.append(rejected)
        write(output / "negative-auth.json", negative_auth)
        result["negative_auth_passed"] = True
        initialize()
        tools = request("tools/list", {})["result"]["tools"]
        if any(tool["name"] == "edt.help" for tool in tools):
            result["compact_catalog"] = [tool["name"] for tool in tools]
            tools = request("tools/list", {"profile": "legacy"})["result"]["tools"]
        result["startup_validation"] = startup_log_report(output / "workspace/.metadata/.log")
        require(result["startup_validation"]["passed"], "framework startup has no unresolved or timed-out bundles")
        if profile.get("verify_tools", False):
            require({"write_file", "get_diagnostics"}.issubset({tool["name"] for tool in tools}),
                    "native write and diagnostics published in MCP catalog")
        if profile.get("verify_yaxunit_contract", False):
            yaxunit = next(tool for tool in tools if tool["name"] == "run_yaxunit_tests")
            properties = yaxunit["inputSchema"]["properties"]
            require({"tests", "allow_all_tests", "expected_contexts"}.issubset(properties),
                    "native YAxUnit exact selection schema published")
        definition = next(tool for tool in tools if tool["name"] == "agent_worker")
        require("assignment" in definition["inputSchema"]["properties"]["specification"]["properties"],
                "worker assignment schema exposed")
        result["startup_to_tools_ms"] = (time.perf_counter_ns() - beginning) / 1_000_000
        assignment = {"schema_version": 1, "architecture": "Keep the exported function and ask before dependent changes.",
                      "configuration": "Synthetic WorkerPilot project for the worker protocol acceptance.",
                      "bsp": "Standalone synthetic fixture without BSP.", "rules": "Preserve the exported entry point.",
                      "acceptance_criteria": "Return a question and resume using the recorded architect decision.",
                      "read_files": [profile["input_file"]], "write_files": [profile["input_file"]], "tests": []}
        if assignment_schema == 2:
            assignment = versioned_assignment(assignment, project)
        specification = {"request_id": "architect-live-" + uuid.uuid4().hex,
                         "task": "ASK_ARCHITECT_FIXTURE. Inspect the source and ask the architect before dependent changes.",
                         "project_path": str(project), "profile": "code", "provider_id": "fixture", "model": mock.MODEL,
                         "assignment": assignment, "allowed_tools": ["read_file", "edit_file", "ask_architect"],
                         "input_files": [profile["input_file"]] + (["worker-context.json"] if assignment_schema == 2 else []),
                         "max_steps": 6, "timeout_ms": 30000,
                         "experiment_arm": "native-architect-protocol", "attempt": 1}
        if profile.get("verify_versioned_admission", False):
            legacy = json.loads(json.dumps(specification))
            legacy["request_id"] = "legacy-admission-" + uuid.uuid4().hex
            legacy["assignment"]["schema_version"] = 1
            for key in ["context_sources", "context_revision", "context_evidence"]:
                legacy["assignment"].pop(key, None)
            rejected = request("tools/call", {"name": "agent_worker", "arguments": {"action": "submit", "specification": legacy}})
            require(rejected["result"].get("isError") is True, "new legacy-context task rejected before model access")
            write(output / "legacy-admission-rejected.json", rejected)
            result["legacy_admission_rejected"] = True
        first = worker({"action": "submit", "specification": specification})
        waiting = terminal(first["job_id"])
        result["question_attempt"] = waiting
        if profile.get("package_gate"):
            installed = json.loads((output / "package-installation.json").read_text(encoding="utf-8"))
            require(waiting["environment"]["worker_build"] == installed["version"],
                    "worker reports the version of its actually installed bundle")
        require(waiting["status"] == "WAITING_ARCHITECT", "architect handoff status")
        if assignment_schema == 2:
            require(waiting["context_before"] == waiting["context_after"], "versioned context preserved at architect handoff")
        require(waiting["metrics"]["model_requests"] == 2, "question model requests")
        require(waiting["metrics"]["tool_calls"] == 2, "question tool calls")
        require(sha(source) == before, "dependent edit did not change source")
        require(waiting["result"]["execution_info"]["model"] == mock.MODEL, "fixture model selected")
        if profile.get("verify_worker_reconnect", False):
            previous_session = session
            session = None
            initialize()
            require(bool(previous_session and session and session != previous_session), "observer opened a new MCP session")
            recovered = worker({"action": "result", "job_id": first["job_id"]})
            require(recovered == waiting, "the new session reads the same waiting job, metrics and architect question")
            result["observer_reconnect"] = {"session_rotated": True, "job_id": first["job_id"],
                                            "status": recovered["status"], "phase": recovered["progress"]["phase"]}
        question = waiting["result"]["question"]
        revised = {**assignment, "architecture": "Approved clarified architecture retaining the exported function."}
        answer = {"answer_id": "reply-" + uuid.uuid4().hex, "question_id": question["question_id"],
                  "specification_sha256": waiting["specification_sha256"], "message": "Keep the existing exported entry point.",
                  "classification": "context_already_sufficient", "elapsed_ms": 1, "verified_inputs": waiting["inputs_after"],
                  "revised_assignment": revised}
        if assignment_schema == 2:
            answer["verified_context"] = waiting["context_after"]
        worker({"action": "answer", "job_id": first["job_id"], "answer": answer})
        resumed_spec = {**specification, "request_id": "resumed-" + uuid.uuid4().hex, "attempt": 2,
                        "previous_job_id": first["job_id"], "architect_answer_id": answer["answer_id"], "assignment": revised}
        resumed = worker({"action": "submit", "specification": resumed_spec})
        completed = terminal(resumed["job_id"])
        result["continuation_attempt"] = completed
        require(completed["status"] == "COMPLETED", "continuation status")
        if profile.get("verify_worker_progress", False):
            observations = result["observed_job_progress"]
            first_phases = [entry["phase"] for entry in observations[first["job_id"]]]
            resumed_phases = [entry["phase"] for entry in observations[resumed["job_id"]]]
            require(first["progress"]["phase"] == "queued", "worker submit reports the queue")
            require("waiting_for_model" in first_phases and first_phases[-1] == "waiting_for_architect",
                    "first worker exposes model waiting and the architect handoff")
            require("waiting_for_model" in resumed_phases and resumed_phases[-1] == "finished",
                    "resumed worker exposes model waiting and completion")
        if assignment_schema == 2:
            require(completed["context_before"] == waiting["context_after"] == completed["context_after"],
                    "continuation uses the architect-verified context")
        require("ARCHITECT_FIXTURE_RESUMED" in completed["result"]["response"], "continuation reply")
        require(completed["metrics"]["model_requests"] == 1 and completed["metrics"]["tool_calls"] == 0,
                "continuation call counts")
        require(sha(source) == before, "continuation preserved source")
        deadline = time.monotonic() + 3
        events = []
        while time.monotonic() < deadline:
            try:
                events = [json.loads(line) for line in (output / "provider.jsonl").read_text(encoding="utf-8").splitlines()]
            except (OSError, ValueError):
                events = []
            if len(events) >= 3:
                break
            time.sleep(0.01)
        require(len(events) == 3, "independent provider request count")
        if profile.get("accounting_fixtures"):
            recorded = json.loads((output / "accounting-fixtures.json").read_text(encoding="utf-8"))["responses"]
            require(len(recorded) == 3, "architect replay contains exactly three responses")
            result["accounting_verification"] = {
                "question": verify_replayed_accounting(waiting["metrics"], recorded[:2]),
                "continuation": verify_replayed_accounting(completed["metrics"], recorded[2:])}
            for attempt in [waiting, completed]:
                for span in attempt["metrics"]["model_spans"]:
                    require(span["requested_model"] == mock.MODEL, "requested replay fixture model")
            for event in events:
                for message in event["request"]["messages"]:
                    if message["role"] == "assistant":
                        require(not {"usage", "cost", "generation_id", "finish_reason", "model"}.intersection(message),
                                "accounting is outside the model conversation")
            result["accounting_verification"]["conversation_unchanged"] = True
        for event in events:
            require({tool["function"]["name"] for tool in event["request"]["tools"]}
                    == {"read_file", "edit_file", "ask_architect"}, "model tools confined to assignment")
        tool_message = next(message for message in events[1]["request"]["messages"] if message["role"] == "tool")
        read_result = json.loads(tool_message["content"])
        verify_read(read_result, mock.INITIAL_SOURCE)
        result["read_tool_success"] = True
        result["source_first_line_observed"] = True
        result["complete_source_observed"] = True
        result["provider_request_count"] = len(events)
        result["architect_provider_request_count"] = len(events)
        if profile.get("verify_tools", False):
            sentinel = output / "projects/OtherProject/Module.bsl"
            sentinel.parent.mkdir(exist_ok=False)
            sentinel.write_bytes(b"// Private scope verification sentinel\n")
            sentinel_sha256 = sha(sentinel)
            tool_spec = {**specification, "request_id": "tools-" + uuid.uuid4().hex,
                         "task": "VERIFY_TOOLS_FIXTURE. Exercise the assigned file and diagnostics tools.",
                         "allowed_tools": ["read_file", "write_file", "get_diagnostics", "ask_architect"],
                         "experiment_arm": "native-worker-tools"}
            submitted = worker({"action": "submit", "specification": tool_spec})
            tool_result = terminal(submitted["job_id"])
            require(tool_result["status"] == "COMPLETED", "native tool verification completed")
            require(source.read_text(encoding="utf-8-sig") == mock.EXPECTED_SOURCE,
                    "native worker wrote the complete expected source")
            deadline = time.monotonic() + 3
            tool_request = None
            while time.monotonic() < deadline and tool_request is None:
                try:
                    captured = [json.loads(line) for line in (output / "provider.jsonl").read_text(encoding="utf-8").splitlines()]
                    tool_request = next((event["request"] for event in captured if any(
                        message.get("role") == "tool" and message.get("tool_call_id") == "fixture-project"
                        for message in event["request"]["messages"])), None)
                except (OSError, ValueError):
                    pass
                if tool_request is None:
                    time.sleep(0.01)
            require(tool_request is not None, "independent native tool responses captured")
            outcomes = {message["tool_call_id"]: json.loads(message["content"])
                        for message in tool_request["messages"] if message.get("role") == "tool"}
            for identifier in ["fixture-write", "fixture-project", "fixture-file", "fixture-module"]:
                require(outcomes[identifier]["ok"] is True, identifier + " succeeded")
            for identifier in ["fixture-other-project", "fixture-all", "fixture-outside-read",
                               "fixture-outside-write", "fixture-empty-write"]:
                require(outcomes[identifier]["ok"] is False, identifier + " rejected")
            for identifier in ["fixture-other-project", "fixture-outside-read", "fixture-outside-write"]:
                require(outcomes[identifier]["code"] == "WORKER_SCOPE_DENIED", identifier + " refused by the worker scope")
            require(sha(sentinel) == sentinel_sha256, "unassigned file preserved by the negative calls")
            reset_spec = {**specification, "request_id": "reset-" + uuid.uuid4().hex,
                          "task": "RESET_FIXTURE. Restore the assigned initial source.",
                          "allowed_tools": ["read_file", "write_file", "ask_architect"],
                          "experiment_arm": "native-worker-tools-reset"}
            reset = worker({"action": "submit", "specification": reset_spec})
            restored = terminal(reset["job_id"])
            require(restored["status"] == "COMPLETED" and sha(source) == before, "worker restored fixture")
            result["tool_verification"] = {"job": tool_result, "outcomes": outcomes, "reset_job": restored,
                                           "unassigned_source_sha256": sentinel_sha256,
                                           "semantic_bsl_validation": False,
                                           "scope": "Native write and diagnostic routing on a generic Eclipse file project"}
            write(output / "tool-verification.json", result["tool_verification"])
        if profile.get("verify_yaxunit_contract", False):
            rejected = request("tools/call", {"name": "run_yaxunit_tests", "arguments": {
                "project_name": profile["project_name"], "tests": ["Suite.Happy"], "timeout_s": 0}})
            require(rejected["result"].get("isError") is True, "invalid YAxUnit timeout rejected")
            text = next(part["text"] for part in rejected["result"]["content"] if part["type"] == "text")
            failure = json.loads(text.removeprefix("Error: "))
            require(failure.get("error_code") == "INVALID_ARGUMENT", "typed YAxUnit argument refusal")
            require(failure.get("command") == {} and "pid" not in failure, "no client started for invalid request")
            result["yaxunit_contract"] = {"exact_selection_schema": True, "invalid_timeout": failure,
                                          "client_execution": False}
        if verify is not None:
            if profile.get("subscription_tool_catalog"):
                result["provider_catalog"] = verify(worker, request, terminal, output, profile, request_llm)
            else:
                result["native_yaxunit"] = verify(worker, request, terminal, output, profile)
        result["checkpoint"] = worker({"action": "checkpoint"})
        require(result["checkpoint"]["saved"] is True, "workspace checkpoint")
        result["status"] = "passed"
    except Exception as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
    finally:
        if edt is not None and edt.poll() is None:
            try:
                result["resources_before_shutdown"] = sample_pid(edt.pid)
                result["resources_before_shutdown"]["scope"] = "EDT JVM OS-reported peaks through pre-shutdown; excludes native1C children"
            except OSError as measurement_failure:
                result["resource_measurement_error"] = str(measurement_failure)
        result["edt_stop"] = lifecycle.stop_edt(edt, lifecycle.GRACEFUL_STOP)
        result["provider_stop"] = lifecycle.stop_owned(provider)
        try:
            result["provider_request_count"] = len((output / "provider.jsonl").read_text(encoding="utf-8").splitlines())
        except OSError:
            result["provider_request_count"] = 0
        result["input_sha256_after"] = sha(source)
        result["input_preserved"] = result["input_sha256_after"] == before
        result["shared_source_sha256_after"] = sha(shared_source)
        result["shared_source_preserved"] = result["shared_source_sha256_after"] == shared_before
        result["private_keyring_created"] = (security / "secure_storage").exists()
        result["workspace_shutdown_clean"] = (result.get("checkpoint", {}).get("saved") is True
                                               and result["edt_stop"]["graceful_exit_confirmed"])
        if not cleanup_complete(result) or not result["shared_source_preserved"]:
            result["status"] = "failed"
        write(output / "result.json", result)
    print(json.dumps({key: result[key] for key in ["status", "output", "input_preserved", "workspace_shutdown_clean"]}), flush=True)
    return result


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--profile", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    arguments = parser.parse_args()
    outcome = run(arguments.profile.resolve(), arguments.output.resolve())
    raise SystemExit(0 if outcome["status"] == "passed" else 1)

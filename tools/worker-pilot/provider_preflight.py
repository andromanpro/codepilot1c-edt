"""Preflight a synthetic DeepSeek series through the recording adapter and audit CLI."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import threading
import time

from recording_provider import (MODEL, REQUEST_LIMIT, REQUEST_TIMEOUT_SECONDS, TOKEN_LIMIT,
                                RecordingProvider, RoutedAuditHelper, load_helper, money,
                                make_server, seal_budget)


def catalog_model(helper, output):
    status, headers, raw = helper.request_bytes(
        "https://openrouter.ai/api/v1/models", "GET", {"Accept": "application/json"}, None, 30)
    helper.atomic_write_bytes(output / "models-raw.json", raw)
    helper.atomic_write_json(output / "models-receipt.json", {
        "http_status": status, "sha256": hashlib.sha256(raw).hexdigest(),
        "response_headers": helper.safe_response_headers(headers), "captured_utc": helper.utc_now(),
        "network": helper.route_info})
    if status != 200:
        raise RuntimeError("Model catalog request failed after preserving its raw response")
    matches = [item for item in json.loads(raw)["data"] if item.get("id") == MODEL]
    if len(matches) != 1:
        raise ValueError("The exact requested model is absent or ambiguous in the catalog")
    return matches[0]


def audit_command(helper_file, prompt, output, endpoint, index):
    return [sys.executable, str(helper_file), "--model", MODEL,
            "--prompt-file", str(prompt), "--output-dir", str(output / "audit"),
            "--name", "synthetic-context-" + str(index), "--endpoint", endpoint,
            "--api-key-env", "CODEPILOT_PREFLIGHT_LOCAL_TOKEN", "--max-tokens", str(TOKEN_LIMIT),
            "--timeout-seconds", str(REQUEST_TIMEOUT_SECONDS + 15)]


def catalog_batches(catalog):
    from jsonschema import Draft202012Validator

    raw = catalog.read_bytes()
    definitions = json.loads(raw)["tools"]["result"]["tools"]
    if not 2 <= len(definitions) <= 256:
        raise ValueError("The captured catalog must fit into two batches of at most 128 tools")
    functions = {}
    for definition in definitions:
        name = definition["name"]
        schema = definition["inputSchema"]
        if not re.fullmatch(r"[a-zA-Z0-9_-]{1,64}", name) or name in functions or schema.get("type") != "object":
            raise ValueError("Tool names must be distinct provider-safe identifiers with object input schemas")
        Draft202012Validator.check_schema(schema)
        functions[name] = {"type": "function", "function": {"name": name,
                            "description": definition["description"], "parameters": schema}}
    exported = json.dumps(list(functions.values()), ensure_ascii=False)
    if re.search(r"(?i)\b[a-z]:[/\\\\]+(?:users|workai|private|appdata|edt_workspace)[/\\\\]"
                 r"|\bsk-[A-Za-z0-9_\-]{20,}|\beyJ[A-Za-z0-9_\-]{20,}|\b192\.168\.\d+\.\d+", exported):
        raise ValueError("The captured definitions require review for workspace addresses or credential material")
    probes = {
        "edt_creation_defaults": {"project": "SchemaFixture", "class_name": "Catalog", "fields": ["Name"]},
        "edt_ui_run": {"action": "start", "project": "SchemaFixture",
                       "base_uuid": "30ba59be-01d6-4d04-b80b-f015c3322388", "idempotency_key": "schema-proof",
                       "driver": "testpilot", "steps": [{"action": "open", "expected_form": "SchemaFixture",
                           "expect": {"form": "SchemaFixture"}, "navigation_link": "e1cib/list/Document.SchemaFixture"}]},
    }
    remaining = [function for name, function in functions.items() if name not in probes]
    batches = []
    for index, (name, arguments) in enumerate(probes.items()):
        anchor = functions[name]
        Draft202012Validator(anchor["function"]["parameters"]).validate(arguments)
        batch = [anchor, *remaining[index::2]]
        batches.append((name, arguments, batch))
    return hashlib.sha256(raw).hexdigest(), batches


def catalog_probe_prompt(name, arguments):
    return ("This is a schema compatibility probe with an entirely fictional configuration. "
            "Request exactly one call to " + name + " with these exact JSON arguments: "
            + json.dumps(arguments, ensure_ascii=False) + ". Do not call any other function.")


def verify_catalog(provider, batches, output, helper, result):
    from jsonschema import Draft202012Validator

    rows = result["tool_compatibility"]["batches"]
    for index, (name, expected, definitions) in enumerate(batches, 1):
        status, _, raw = provider.complete({"model": MODEL, "messages": [
            {"role": "user", "content": catalog_probe_prompt(name, expected)}],
                                           "tools": definitions, "tool_choice": "auto", "max_tokens": TOKEN_LIMIT})
        run = output / "provider-receipts" / f"request-{index:04d}"
        receipt = json.loads((run / "receipt.json").read_text(encoding="utf-8"))
        row = {"tool_count": len(definitions), "requested_tool": name, "http_status": status,
               "request_sha256": receipt["request_sha256"], "receipt": str(run / "receipt.json"),
               "raw_response_sha256": receipt.get("raw_sha256"), "status": "recorded"}
        rows.append(row)
        helper.atomic_write_json(output / "result.json", result)
        if status != 200 or receipt["status"] != "passed":
            raise RuntimeError("Provider rejected or truncated the captured schema batch; inspect the saved response")
        response = json.loads(raw)
        calls = response["choices"][0]["message"].get("tool_calls", [])
        if len(calls) != 1 or calls[0]["function"]["name"] != name:
            raise ValueError("Provider response did not request its designated schema probe")
        arguments = json.loads(calls[0]["function"]["arguments"])
        Draft202012Validator(definitions[0]["function"]["parameters"]).validate(arguments)
        if arguments != expected:
            raise ValueError("Provider response changed the known synthetic arguments")
        row.update(status="passed", generation_id=receipt["generation_id"], usage=receipt["usage"], cost=receipt["cost"],
                   finish_reason=receipt["finish_reason"], upstream_wall_ms=receipt["upstream_wall_ms"])
        helper.atomic_write_json(output / "result.json", result)


def run(args):
    helper_file = args.audit_helper.resolve(strict=True)
    prompts = [path.resolve(strict=True) for path in args.prompt_file]
    catalog = getattr(args, "tool_catalog", None)
    if catalog is not None and (prompts or args.catalog_only):
        raise ValueError("Catalog compatibility requires its own explicitly bounded run")
    if len(prompts) > REQUEST_LIMIT:
        raise ValueError("The synthetic series exceeds the request allowance")
    if not args.catalog_only and not prompts and catalog is None:
        raise ValueError("At least one explicit synthetic prompt is required")
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    helper = RoutedAuditHelper(load_helper(helper_file), args.proxy_uri)
    result = {"status": "starting", "started_utc": helper.utc_now(), "model": MODEL,
              "network": helper.route_info, "computer_use": False,
              "scope": "Real provider and supplied synthetic context only, without EDT or tool execution",
              "model_requests": 0, "audit_runs": []}
    helper.atomic_write_json(output / "result.json", result)
    provider = server = thread = None
    started = time.perf_counter()
    try:
        card = catalog_model(helper, output)
        helper.atomic_write_json(output / "model.json", card)
        result["catalog_model_verified"] = True
        if args.catalog_only:
            result["status"] = "passed_catalog_only"
            return result
        input_price = money(args.input_price_per_million)
        output_price = money(args.output_price_per_million)
        if (money(card["pricing"]["prompt"], allow_zero=True) * 1000000 > input_price
                or money(card["pricing"]["completion"], allow_zero=True) * 1000000 > output_price):
            raise ValueError("Catalog price exceeds the declared provider price ceiling")
        if catalog is not None:
            catalog = catalog.resolve(strict=True)
            catalog_sha256, batches = catalog_batches(catalog)
            helper.atomic_write_bytes(output / "captured-tools.json", catalog.read_bytes())
            result["tool_compatibility"] = {"catalog_sha256": catalog_sha256,
                                            "scope": "Exact legacy MCP schemas, buffered provider registration and two generated calls",
                                            "reasoning_effort_requested": "xhigh", "batches": []}
            provider = RecordingProvider(helper, output / "provider-receipts", output / "budget.json",
                                         spend_limit_usd=args.spend_limit_usd, input_price_per_million=input_price,
                                         output_price_per_million=output_price, request_limit=len(batches),
                                         reasoning_effort="xhigh")
            verify_catalog(provider, batches, output, helper, result)
            result["status"] = "passed_tool_catalog"
            return result
        provider = RecordingProvider(helper, output / "provider-receipts", output / "budget.json",
                                     spend_limit_usd=args.spend_limit_usd,
                                     input_price_per_million=input_price,
                                     output_price_per_million=output_price)
        server = make_server(provider, 0)
        server.daemon_threads = False
        thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.05})
        thread.start()
        endpoint = "http://127.0.0.1:" + str(server.server_address[1]) + "/v1/chat/completions"
        environment = {**os.environ, "NO_PROXY": "127.0.0.1,localhost", "no_proxy": "127.0.0.1,localhost",
                       "CODEPILOT_PREFLIGHT_LOCAL_TOKEN": "synthetic-loopback-token", "PYTHONUTF8": "1"}
        for index, prompt in enumerate(prompts, 1):
            prompt_snapshot = output / ("prompt-" + str(index) + ".md")
            prompt_snapshot.write_bytes(prompt.read_bytes())
            process = subprocess.run(audit_command(helper_file, prompt_snapshot, output, endpoint, index),
                                     env=environment, capture_output=True, timeout=REQUEST_TIMEOUT_SECONDS + 60,
                                     creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
            helper.atomic_write_bytes(output / ("audit-" + str(index) + "-stdout.log"), process.stdout)
            helper.atomic_write_bytes(output / ("audit-" + str(index) + "-stderr.log"), process.stderr)
            summary = json.loads(process.stdout.decode("utf-8"))
            result["audit_runs"].append(summary)
            result["model_requests"] = provider.health()["reserved_requests"]
            helper.atomic_write_json(output / "result.json", result)
            if process.returncode != 0:
                raise RuntimeError("Audit CLI reported an unsuccessful response, inspect the saved raw data")
            if provider.health()["halted"]:
                raise RuntimeError("Recording adapter halted admission, inspect the budget and receipt")
        result["status"] = "passed_provider_calls"
    except Exception as failure:
        result.update(status="failed", error_type=type(failure).__name__, error=str(failure))
    finally:
        if provider is not None:
            result["grant_seal"] = seal_budget(output / "budget.json", "synthetic_preflight_finished")
        if server is not None:
            if thread is not None and thread.is_alive():
                server.shutdown()
            server.server_close()
            if thread is not None and thread.ident is not None:
                thread.join()
        if provider is not None:
            result["provider_final"] = provider.health()
            result["model_requests"] = result["provider_final"]["reserved_requests"]
            provider.close()
        result.update(completed_utc=helper.utc_now(), elapsed_ms=(time.perf_counter() - started) * 1000)
        helper.atomic_write_json(output / "result.json", result)
    return result


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--audit-helper", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--proxy-uri", required=True)
    parser.add_argument("--prompt-file", type=Path, action="append", default=[])
    parser.add_argument("--catalog-only", action="store_true")
    parser.add_argument("--tool-catalog", type=Path, help="Verify a captured legacy MCP tools/list in two paid schema batches")
    parser.add_argument("--spend-limit-usd", default="0.50")
    parser.add_argument("--input-price-per-million", default="0.50")
    parser.add_argument("--output-price-per-million", default="2.00")
    outcome = run(parser.parse_args())
    print(json.dumps(outcome, ensure_ascii=False))
    raise SystemExit(0 if outcome["status"].startswith("passed_") else 1)

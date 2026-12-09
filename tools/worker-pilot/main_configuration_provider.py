"""Private deterministic provider for behavioral main-configuration delivery."""

import argparse
from copy import deepcopy
import importlib.util
import hashlib
import json
import os
from pathlib import Path
import re
import time


def load_shared():
    specification = importlib.util.spec_from_file_location("main_fixture_shared", Path(__file__).with_name("mock_provider.py"))
    module = importlib.util.module_from_spec(specification)
    specification.loader.exec_module(module)
    return module


shared = load_shared()
original_completion = shared.completion
MODEL = shared.MODEL
MAIN_MODULE = "src/CommonModules/NativeMainOracle/Module.bsl"
PREFIX = "DELIVER_MAIN_CONFIGURATION_FIXTURE|"
GATE_ROOT = None


def atomic_write(path, value):
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    deadline = time.monotonic() + 0.5
    while True:
        try:
            os.replace(temporary, path)
            return
        except PermissionError:
            if time.monotonic() >= deadline:
                raise
            time.sleep(0.01)


def delivery_gate(payload):
    if GATE_ROOT is None:
        return
    directory = GATE_ROOT / "main-delivery"
    directory.mkdir(parents=True, exist_ok=False)
    atomic_write(directory / "request.json", payload)
    deadline = time.monotonic() + 90
    state = {"phase": "waiting", "started_unix_s": time.time(), "timeout_s": 90,
             "deadline_unix_s": time.time() + 90,
             "request_sha256": hashlib.sha256((directory / "request.json").read_bytes()).hexdigest()}
    atomic_write(directory / "ready.json", state)
    ready_hash = hashlib.sha256((directory / "ready.json").read_bytes()).hexdigest()
    try:
        while time.monotonic() < deadline:
            if (directory / "cancel.json").is_file():
                raise ValueError("The independent pre-test checkpoint was cancelled")
            release_file = directory / "release.json"
            if release_file.is_file():
                release = json.loads(release_file.read_text(encoding="utf-8"))
                checkpoint = GATE_ROOT.parent / "main-acceptance/pre-test-checkpoint.json"
                if (release.get("ready_sha256") != ready_hash or not checkpoint.is_file()
                        or release.get("checkpoint_sha256") != hashlib.sha256(checkpoint.read_bytes()).hexdigest()):
                    raise ValueError("Pre-test release is not linked to this delivery and the independent checkpoint")
                state.update(phase="released", finished_unix_s=time.time(), release=release)
                atomic_write(directory / "state.json", state)
                return
            time.sleep(0.02)
        raise TimeoutError("The independent pre-test checkpoint expired")
    except (ValueError, TimeoutError):
        state.update(phase="failed", finished_unix_s=time.time())
        atomic_write(directory / "state.json", state)
        raise


def content_text(content):
    if isinstance(content, str):
        return content
    if isinstance(content, list) and all(isinstance(part, dict) and part.get("type") == "text"
                                         and isinstance(part.get("text"), str) for part in content):
        return "\n".join(part["text"] for part in content)
    raise ValueError("String or text-part array content required")


def tool_response(payload, identifier):
    messages = [message for message in payload["messages"]
                if message.get("role") == "tool" and message.get("tool_call_id") == identifier]
    if len(messages) != 1:
        raise ValueError("One actual response for " + identifier + " required")
    result = json.loads(content_text(messages[0]["content"]))
    if result.get("ok") is not True:
        raise ValueError("Actual tool response failed: " + identifier)
    return result.get("data")


def completion(payload):
    user_texts = [content_text(message.get("content", "")) for message in payload.get("messages", [])
                  if message.get("role") == "user"]
    tasks = [text.splitlines()[0] for text in user_texts if text.startswith(PREFIX)]
    if not tasks:
        test_tasks = [text.splitlines()[0] for text in user_texts if text.startswith("RUN_YAX_FIXTURE|")]
        allowed = {"RUN_YAX_FIXTURE|CpUpgradeForms|Тесты_NativeMain." + method
                   for method in ["ПроверкаСуммы", "ПреднамереннаяОшибка", "ОжиданиеОтмены"]}
        if len(test_tasks) != 1 or test_tasks[0] not in allowed:
            raise ValueError("An explicit main-configuration fixture marker is required")
        normalized = deepcopy(payload)
        for message in normalized["messages"]:
            if message.get("role") == "user":
                message["content"] = content_text(message.get("content", ""))
        return original_completion(normalized)
    if len(tasks) != 1 or payload.get("model") != MODEL or payload.get("stream"):
        raise ValueError("One buffered main-configuration fixture assignment required")
    _, project, test = tasks[0].split("|")
    if project != "CpUpgradeForms" or test != "Тесты_NativeMain.ПроверкаСуммы":
        raise ValueError("Exact private main project and immutable oracle test required")
    completed = {message.get("tool_call_id") for message in payload["messages"] if message.get("role") == "tool"}
    path = project + "/" + MAIN_MODULE
    if "main-test" in completed:
        tool_response(payload, "main-test")
        message = {"role": "assistant", "content": "MAIN_CONFIGURATION_FIXTURE_FINISHED. Primary evidence requires independent acceptance."}
        finish = "stop"
    else:
        if "main-delivery" in completed:
            tool_response(payload, "main-delivery")
            delivery_gate(payload)
            identifier, name = "main-test", "run_yaxunit_tests"
            arguments = {"project_name": project, "tests": [test], "expected_contexts": {test: "Сервер"}, "timeout_s": 120}
        elif "main-readback" in completed:
            data = str(tool_response(payload, "main-readback"))
            if "Возврат Левое + Правое;" not in data or "Возврат Левое - Правое;" in data:
                raise ValueError("Actual saved main source does not contain the behavioral change")
            identifier, name, arguments = "main-delivery", "edt_diagnostics", {}
        elif "main-write" in completed:
            tool_response(payload, "main-write")
            identifier, name, arguments = "main-readback", "read_file", {"path": path}
        elif "main-read" in completed:
            data = str(tool_response(payload, "main-read"))
            lines = [match.group(1) for line in data.splitlines() if (match := re.match(r"^\s*\d+ \| (.*)$", line))]
            source = "\n".join(lines) + "\n"
            if source.count("Возврат Левое - Правое;") != 1 or "Возврат Левое + Правое;" in source:
                raise ValueError("Actual numbered source must contain the single assigned old calculation")
            identifier, name = "main-write", "write_file"
            arguments = {"path": path, "content": source.replace("Возврат Левое - Правое;", "Возврат Левое + Правое;"),
                         "overwrite": True}
        else:
            identifier, name, arguments = "main-read", "read_file", {"path": path}
        message = {"role": "assistant", "content": "", "tool_calls": [
            {"id": identifier, "type": "function", "function": {"name": name, "arguments": json.dumps(arguments, ensure_ascii=False)}}]}
        finish = "tool_calls"
    return {"id": "main-configuration-fixture", "object": "chat.completion", "model": MODEL,
            "choices": [{"index": 0, "message": message, "finish_reason": finish}]}


def main():
    global GATE_ROOT
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", required=True, type=int)
    parser.add_argument("--log", required=True, type=Path)
    parser.add_argument("--receipts", required=True, type=Path)
    parser.add_argument("--capture-requests", action="store_true")
    args = parser.parse_args()
    if not 1024 <= args.port <= 65535:
        parser.error("Unprivileged loopback port required")
    GATE_ROOT = args.receipts.resolve()
    shared.completion = completion
    shared.serve(args.port, args.log, capture_requests=True)


if __name__ == "__main__":
    main()

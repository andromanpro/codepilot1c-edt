# SPDX-License-Identifier: AGPL-3.0-only
"""Run bounded semantic steps in an already authenticated 1C web client."""

import hashlib
import io
import json
import os
from pathlib import Path
import re
import sys
import time
from urllib.parse import urlsplit


_ACTIONS = {
    "select_section": {"caption"},
    "command": {"caption"},
    "input": {"field", "value"},
    "press": {"key"},
    "observe": set(),
}
_KEYS = {"Enter", "Escape", "Shift+F11"}

_HIGHLIGHT_LAYOUT = r"""names => {
    const ids = Array.from(document.querySelectorAll('[id]'));
    const elements = names.map(name => {
        const matches = ids.filter(node => node.id === name || node.id.replace(/^form\d+_/, '') === name);
        if (matches.length !== 1) return {name, state: matches.length ? 'ambiguous' : 'missing'};
        const element = matches[0];
        const rect = element.getBoundingClientRect();
        if (!element.checkVisibility({visibilityProperty: true, opacityProperty: true}) ||
            rect.width < 1 || rect.height < 1 || rect.left < 0 || rect.top < 0 ||
            rect.right > innerWidth || rect.bottom > innerHeight) return {name, state: 'not_in_viewport'};
        const hit = document.elementFromPoint(rect.left + rect.width / 2, rect.top + rect.height / 2);
        if (!hit || !element.contains(hit)) return {name, state: 'occluded'};
        return {name, state: 'located', id: element.id, rect: [Math.floor(rect.left), Math.floor(rect.top),
                Math.ceil(rect.right) - 1, Math.ceil(rect.bottom) - 1]};
    });
    return {elements, viewport: [innerWidth, innerHeight], scroll: [scrollX, scrollY]};
}"""


def validate(steps):
    if not isinstance(steps, list) or not 1 <= len(steps) <= 16:
        raise ValueError("A web scenario requires 1..16 steps")
    for step in steps:
        if not isinstance(step, dict) or not isinstance(step.get("action"), str):
            raise ValueError("Each web step requires an action")
        action = step["action"]
        if action not in _ACTIONS or set(step) - {"highlight_elements"} != _ACTIONS[action] | {"action", "expect"}:
            raise ValueError("Unsupported web action or fields")
        if "highlight_elements" in step:
            names = step["highlight_elements"]
            if (not isinstance(names, list) or not 1 <= len(names) <= 8
                    or any(not isinstance(name, str) or not name.strip() or len(name) > 128 for name in names)
                    or len(set(names)) != len(names)):
                raise ValueError("highlight_elements requires 1..8 unique exact element names")
        for name in _ACTIONS[action]:
            if not isinstance(step[name], str) or len(step[name]) > 1200 or (name != "value" and not step[name]):
                raise ValueError("Invalid web action value")
        if action == "press" and step["key"] not in _KEYS:
            raise ValueError("Unsupported web key")
        expected = step["expect"]
        if (not isinstance(expected, dict) or not expected
                or not expected.keys() <= {"command", "field", "message", "table", "unclipped_spreadsheet"}):
            raise ValueError("Each web step requires an explicit observed postcondition")
        for name in ("command", "message", "unclipped_spreadsheet"):
            if name in expected and (not isinstance(expected[name], str) or not 1 <= len(expected[name]) <= 1200):
                raise ValueError("Invalid web postcondition")
        if "field" in expected:
            field = expected["field"]
            if (not isinstance(field, dict) or set(field) != {"id", "value"} or not isinstance(field["id"], str)
                    or not isinstance(field["value"], (str, bool)) or len(str(field["value"])) > 1200):
                raise ValueError("Invalid web field postcondition")
        if "table" in expected:
            table = expected["table"]
            if (not isinstance(table, dict) or set(table) != {"name", "columns", "rendered_rows"}
                    or not isinstance(table["name"], str) or not table["name"]
                    or not isinstance(table["columns"], list) or not 1 <= len(table["columns"]) <= 32
                    or not isinstance(table["rendered_rows"], list) or len(table["rendered_rows"]) > 50
                    or any(not isinstance(row, list) or len(row) != len(table["columns"])
                           for row in table["rendered_rows"])
                    or any(not isinstance(cell, str) or len(cell) > 1200
                           for line in [table["columns"], *table["rendered_rows"]] for cell in line)):
                raise ValueError("Invalid web table postcondition")


def _field(snapshot, name):
    matches = [field for form in snapshot["forms"] for field in form["fields"]
               if field["id"] == name or re.sub(r"^form\d+_", "", field["id"]) == name]
    return matches[0] if len(matches) == 1 else None


def _observe(snapshot, expected):
    evidence = {}
    verified = True
    if "command" in expected:
        present = expected["command"] in snapshot["commands"]
        evidence["command"] = {"caption": expected["command"], "present": present,
                               "text_limit_reached": snapshot.get("command_text_limit_reached", False)}
        verified &= present
    if "message" in expected:
        match = next((message for message in snapshot["messages"]
                      if not message.get("text_truncated") and message["text"] == expected["message"]), None)
        evidence["message"] = match
        verified &= match is not None
    if "field" in expected:
        value = _field(snapshot, expected["field"]["id"])
        evidence["field"] = value
        verified &= (value is not None and not value.get("value_truncated")
                     and value["value"] == expected["field"]["value"])
    if "unclipped_spreadsheet" in expected:
        sheet = snapshot.get("spreadsheet", {})
        evidence["spreadsheet"] = sheet
        verified &= (sheet.get("name") == expected["unclipped_spreadsheet"] and sheet.get("state") == "observed"
                     and sheet.get("checked_cells", 0) > 0 and sheet.get("clipped") == []
                     and sheet.get("incomplete") is False)
    if "table" in expected:
        target = expected["table"]
        matches = [table for table in snapshot["tables"] if table["name"] == target["name"]]
        if len(matches) != 1:
            evidence["table"] = {"name": target["name"], "matching_tables": len(matches)}
            return False, evidence
        table = matches[0]
        header = table["header"][-1] if table["header"] else []
        columns = [cell["text"] for cell in header]
        indices = [cell["column"] for cell in header]
        rows = [[cell["text"] for cell in row] for row in table["rows"]]
        text_limit = any(cell.get("text_truncated") for row in [header, *table["rows"]] for cell in row)
        evidence["table"] = {"name": table["name"], "columns": columns, "rows": rows,
                             "row_scope": table["row_scope"], "rendered_row_count": table["rendered_row_count"],
                             "row_limit_reached": table["row_limit_reached"],
                             "column_limit_reached": table["column_limit_reached"],
                             "text_limit_reached": text_limit}
        verified &= (not table["row_limit_reached"] and not table["column_limit_reached"] and not text_limit
                     and len(set(indices)) == len(indices)
                     and all([cell["column"] for cell in row] == indices for row in table["rows"])
                     and columns == target["columns"] and rows == target["rendered_rows"])
    return verified, evidence


def _highlight(page, names, directory, index, timeout):
    from PIL import Image, ImageDraw

    layout = page.evaluate(_HIGHLIGHT_LAYOUT, names)
    png = page.screenshot(scale="css", timeout=timeout)
    if len(png) > 8 * 1024 * 1024:
        raise ValueError("Web frame exceeds the evidence size limit")
    original = directory / ("step-%02d-original.png" % index)
    with original.open("xb") as stream:
        stream.write(png)
    source_sha = hashlib.sha256(png).hexdigest()
    artifacts = [{"path": str(original), "sha256": source_sha, "role": "original"}]
    if page.evaluate(_HIGHLIGHT_LAYOUT, names) != layout:
        return {"complete": False, "state": "layout_changed", "artifacts": artifacts}
    with Image.open(io.BytesIO(png)) as source:
        image = source.convert("RGB")
    if list(image.size) != layout["viewport"]:
        return {"complete": False, "state": "viewport_mismatch", "artifacts": artifacts}

    located = [element for element in layout["elements"] if element["state"] == "located"]
    if located:
        draw = ImageDraw.Draw(image)
        for element in located:
            draw.rectangle(element["rect"], outline="#df283e", width=3)
        annotated = directory / ("step-%02d-annotated.png" % index)
        with annotated.open("xb") as stream:
            image.save(stream, format="PNG")
        artifacts.append({"path": str(annotated), "sha256": hashlib.sha256(annotated.read_bytes()).hexdigest(),
                          "source_sha256": source_sha, "role": "annotation"})
    return {"complete": len(located) == len(names), "state": "observed", "elements": layout["elements"],
            "viewport": layout["viewport"], "scroll": layout["scroll"], "artifacts": artifacts}


def run(page, steps, timeout_ms=10000, evidence_dir=None):
    validate(steps)
    if isinstance(timeout_ms, bool) or not isinstance(timeout_ms, int) or not 100 <= timeout_ms <= 30000:
        raise ValueError("Invalid web timeout")
    script = Path(__file__).with_name("web_observation.js").read_text(encoding="utf-8")
    results = []
    artifacts = []
    for index, step in enumerate(steps, 1):
        action = step["action"]
        options = {"maxRows": 50, "spreadsheetName": step["expect"].get("unclipped_spreadsheet")}
        try:
            if action in {"select_section", "command"}:
                visible = page.locator("#curCmdCell .currentItem:visible" if action == "command" else ":visible")
                page.get_by_text(step["caption"], exact=True).and_(visible).click(timeout=timeout_ms)
            elif action == "input":
                field = _field(page.evaluate(script, options), step["field"])
                if field is None or not field["enabled"] or field["readonly"]:
                    raise ValueError("Web field is unavailable or ambiguous")
                page.locator("[id=" + json.dumps(field["id"]) + "]").fill(step["value"], timeout=timeout_ms)
            elif action == "press":
                page.keyboard.press(step["key"])
        except Exception as failure:
            results.append({"step": index, "action": action, "verified": False,
                            "action_error_type": type(failure).__name__})
            break
        deadline = time.monotonic() + timeout_ms / 1000
        while True:
            matched, evidence = _observe(page.evaluate(script, options), step["expect"])
            if matched or time.monotonic() >= deadline:
                break
            page.wait_for_timeout(150)
        if matched and "highlight_elements" in step:
            if evidence_dir is None:
                raise ValueError("The runner needs an owned directory for web screenshot evidence")
            try:
                capture = _highlight(page, step["highlight_elements"], evidence_dir, index, timeout_ms)
                artifacts.extend(capture.pop("artifacts"))
                evidence["highlight"] = capture
                matched = capture["complete"]
            except Exception as failure:
                evidence["highlight"] = {"state": "capture_failed", "error_type": type(failure).__name__}
                matched = False
        results.append({"step": index, "action": action, "verified": matched, "observed": evidence})
        if not matched:
            break
    return {"success": len(results) == len(steps) and all(result["verified"] for result in results),
            "verified_steps": sum(result["verified"] for result in results), "steps": results, "artifacts": artifacts}


def _origin(uri):
    return uri.scheme, uri.hostname, uri.port or (443 if uri.scheme == "https" else 80)


def execute(request):
    """Read the host's publication and credentials, then own one browser context."""
    from playwright.sync_api import sync_playwright

    allowed = {"publication_url", "browser_executable", "username", "password", "steps", "timeout_ms", "evidence_dir"}
    if not isinstance(request, dict) or not request.keys() <= allowed:
        raise ValueError("Invalid web task")
    steps = request.get("steps")
    validate(steps)
    evidence_dir = Path(request["evidence_dir"]).resolve(strict=True) if "evidence_dir" in request else None
    if any("highlight_elements" in step for step in steps) and (evidence_dir is None or not evidence_dir.is_dir()):
        raise ValueError("Web screenshot evidence directory is unavailable")
    timeout = request.get("timeout_ms", 10000)
    if isinstance(timeout, bool) or not isinstance(timeout, int) or not 100 <= timeout <= 30000:
        raise ValueError("Invalid web timeout")
    url = request.get("publication_url")
    if not isinstance(url, str) or len(url) > 2000:
        raise ValueError("Invalid web publication")
    published = urlsplit(url)
    if (published.scheme not in {"http", "https"} or published.hostname not in {"127.0.0.1", "localhost", "::1"}
            or published.username is not None or published.query or published.fragment):
        raise ValueError("An exact loopback publication URL is required")
    scope = published.path.rstrip("/") + "/"
    origin = _origin(published)
    browser_binary = Path(request.get("browser_executable", ""))
    if not browser_binary.is_absolute() or not browser_binary.is_file():
        raise ValueError("A configured browser executable is required")
    username, password = request.get("username", ""), request.get("password", "")
    if any(not isinstance(value, str) or len(value) > 1024 for value in (username, password)):
        raise ValueError("Invalid web login settings")

    def allowed_url(candidate, websocket=False, navigation=False):
        parsed = urlsplit(candidate)
        if websocket:
            parsed = parsed._replace(scheme={"ws": "http", "wss": "https"}.get(parsed.scheme, parsed.scheme))
        return (parsed.username is None and parsed.password is None and _origin(parsed) == origin
                and (not navigation or parsed.path == scope.rstrip("/") or parsed.path.startswith(scope)))

    def serve_publication(route):
        if not allowed_url(route.request.url, navigation=route.request.is_navigation_request()):
            route.abort("blockedbyclient")
            return
        # A continued browser request may follow redirects before Playwright rechecks the route.
        # Fetch a single response and only give the browser a non-redirecting response.
        try:
            # The native 1C server can send raw deflate streams that Chromium tolerates
            # but Playwright's HTTP client rejects. Request the representation it can forward.
            headers = {**route.request.headers, "accept-encoding": "identity"}
            response = route.fetch(headers=headers, max_redirects=0, timeout=20000)
        except Exception:
            route.abort("failed")
            return
        try:
            if 300 <= response.status < 400 and "location" in response.headers:
                route.abort("blockedbyclient")
            else:
                route.fulfill(response=response)
        finally:
            response.dispose()

    def verify_location(page):
        if not allowed_url(page.url, navigation=True):
            raise ValueError("Browser is outside the authorized web publication")

    began = time.monotonic()
    request_result = {"success": False, "browser_closed": False, "stage": "browser_start"}
    try:
        with sync_playwright() as playwright:
            browser = playwright.chromium.launch(executable_path=str(browser_binary), headless=True,
                                                args=["--no-proxy-server", "--disable-background-networking"])
            page = None
            http_failures = []
            try:
                context = browser.new_context(locale="ru-RU", service_workers="block")
                context.route("**/*", serve_publication)
                context.route_web_socket("**/*", lambda socket: socket.connect_to_server()
                                         if allowed_url(socket.url, websocket=True) else socket.close())
                page = context.new_page()
                page.on("requestfailed", lambda item: http_failures.append(
                    {"path": urlsplit(item.url).path[:180], "error": item.failure})
                    if len(http_failures) < 12 and _origin(urlsplit(item.url)) == origin else None)
                request_result["stage"] = "loading_publication"
                page.goto(published._replace(path=scope).geturl(), wait_until="domcontentloaded", timeout=20000)
                verify_location(page)
                request_result["stage"] = "waiting_for_login"
                login = page.locator("#authWindow_basic_login")
                if username or password:
                    login.wait_for(state="visible", timeout=25000)
                else:
                    page.wait_for_function(
                        "()=>document.getElementById('authWindow_basic_login')?.getClientRects().length>0"
                        "||(document.body?.classList.contains('desktop')&&document.title!=='1С:Предприятие')",
                        timeout=25000)
                if login.is_visible():
                    verify_location(page)
                    request_result["stage"] = "submitting_credentials"
                    login.fill(username, timeout=4000)
                    page.locator("#authWindow_basic_password").fill(password, timeout=4000)
                    verify_location(page)
                    page.get_by_role("button", name="Войти", exact=True).click(timeout=4000)
                    login.wait_for(state="hidden", timeout=20000)
                request_result["stage"] = "waiting_for_workspace"
                page.locator("body.main-form.desktop").wait_for(timeout=25000)
                verify_location(page)
                request_result["stage"] = "web_steps"
                request_result.update(run(page, steps, timeout, evidence_dir))
                request_result["stage"] = "completed" if request_result["success"] else "postcondition_failed"
                if not request_result["success"]:
                    observation = Path(__file__).with_name("web_observation.js").read_text(encoding="utf-8")
                    summary = page.evaluate(observation, {"maxRows": 1})
                    request_result["failure_view"] = {"title": summary["title"], "messages": summary["messages"]}
            except Exception:
                if page is not None and not page.is_closed():
                    request_result["page_title"] = page.title()[:200]
                if http_failures:
                    request_result["http_failures"] = http_failures
                raise
            finally:
                browser.close()
                request_result["browser_closed"] = True
    except Exception as failure:
        request_result["error_type"] = type(failure).__name__
        request_result["success"] = False
    request_result["elapsed_ms"] = round((time.monotonic() - began) * 1000)
    return request_result


def _owned_job():
    import win32api
    import win32job

    job = win32job.CreateJobObject(None, "")
    limits = win32job.QueryInformationJobObject(job, win32job.JobObjectExtendedLimitInformation)
    limits["BasicLimitInformation"]["LimitFlags"] |= win32job.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
    win32job.SetInformationJobObject(job, win32job.JobObjectExtendedLimitInformation, limits)
    win32job.AssignProcessToJobObject(job, win32api.GetCurrentProcess())
    return job


def _children_stopped(job):
    import win32job

    deadline = time.monotonic() + 4
    while True:
        counts = win32job.QueryInformationJobObject(job, win32job.JobObjectBasicAccountingInformation)
        if counts["ActiveProcesses"] <= 1:
            return True
        if time.monotonic() >= deadline:
            return False
        time.sleep(0.05)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    limit = 256 * 1024
    job = None
    try:
        if sys.argv[1:] == ["--owned-session"]:
            job = _owned_job()
            print('{"protocol":"codepilot-web-scenario/1","containment":"windows_job"}', flush=True)
        elif sys.argv[1:]:
            raise ValueError("Unsupported web process argument")
        content = sys.stdin.buffer.read(limit + 1)
        if len(content) > limit:
            raise ValueError("Web request exceeds the size limit")
        result = execute(json.loads(content))
    except Exception as error:
        result = {"success": False, "stage": "request_preflight", "error_type": type(error).__name__}
    if job is not None:
        result["children_stopped"] = _children_stopped(job)
        result["success"] = result["success"] and result["children_stopped"]
    encoded = json.dumps(result, ensure_ascii=False)
    if len(encoded.encode("utf-8")) > 1024 * 1024:
        encoded = json.dumps({"success": False, "stage": "web_result", "error_type": "ObservationSizeExceeded",
                              "browser_closed": result.get("browser_closed", False),
                              "children_stopped": result.get("children_stopped", False)})
        result["success"] = False
    print(encoded, flush=True)
    status = 0 if result["success"] else 1
    if job is not None:
        # Keep the kill-on-close handle alive until Windows records the process exit code.
        os._exit(status)
    raise SystemExit(status)

# SPDX-License-Identifier: AGPL-3.0-only
"""Bounded semantic UI adapter over the pinned public testpilot.Client API."""
from collections import Counter
from datetime import datetime, timezone
from decimal import Decimal, InvalidOperation
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import time
import uuid

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from client_binding import Rejected, port_owner

MAX_LINE = 128 * 1024
MAX_REPLY = 256 * 1024
LINK = re.compile(r"e1cib/(?:list|app|data)/[^\s\x00-\x1f]+")
NAME = re.compile(r"[A-Za-z][A-Za-z0-9_]{0,31}")


class Pending(Rejected):
    pass


class ApplicationWindowError(Rejected):
    def __init__(self, dialog_text, description, details):
        message = description or dialog_text
        self.observation = {"form": "ErrorWindow", "message_available": message is not None}
        if dialog_text is not None:
            self.observation["dialog_text"] = dialog_text
        if details:
            self.observation["details"] = details
        super().__init__(message or "1C opened an ErrorWindow, but the dialog text could not be read.")


class Worker:
    def __init__(self, client_factory=None, processes=None):
        self.client_factory = client_factory
        self.processes = processes
        self.client = None
        self.pid = self.birth = self.port = None
        self.connection_id = None
        self.platform_version = None
        self.artifacts = None
        self.sequence = 0
        self.snapshots = {}
        self.links = {}
        self.captures = []
        self.broken = False
        self.dispatched = False
        self.partial = []

    def api(self, target, action, **arguments):
        started = time.perf_counter()
        journal_arguments = arguments
        if action == "set_fields":
            journal_arguments = {"entries": [{"name": element.info.get("name"), "text": value}
                                             for element, value in arguments["values"].items()]}
        event = {"sequence": self.sequence, "action": action, "arguments": journal_arguments,
                 "started_utc": datetime.now(timezone.utc).isoformat()}
        self.sequence += 1
        try:
            if action == "find_objects":
                result = target.find_objects(**arguments)
            elif action == "set_fields":
                result = target.set_fields(arguments["values"])
            else:
                result = target.call(action, **arguments)
            if hasattr(result, "png"):
                event["result"] = {"metadata": result.metadata, "sha256": hashlib.sha256(result.png).hexdigest()}
            elif action == "find_objects":
                event["result"] = {"objects": [item.info for item in result]}
            else:
                event["result"] = result
            return result
        except Exception as failure:
            event["error_type"] = type(failure).__name__
            if hasattr(failure, "result"):
                event["result"] = failure.result
            raise
        finally:
            event["elapsed_ms"] = (time.perf_counter() - started) * 1000
            if self.artifacts is not None:
                path = self.artifacts / ("event-%05d.json" % event["sequence"])
                payload = json.dumps(event, ensure_ascii=False).encode("utf-8")
                if len(payload) > 4 * 1024 * 1024:
                    raise Rejected("Public TestPilot event exceeds the4MiB evidence ceiling")
                with path.open("xb") as output:
                    output.write(payload)

    def identity(self):
        if self.broken or self.client is None:
            raise Rejected("Original TestPilot connection unavailable; no replay")
        self.process_identity()
        if self.client.connection_id != self.connection_id:
            self.broken = True
            raise Rejected("Owned client connection identity changed")

    def process_identity(self):
        process = self.processes.Process(self.pid)
        if not process.is_running() or abs(process.create_time() - self.birth) > .002:
            self.broken = True
            raise Rejected("Owned client process identity changed")
        if port_owner(self.port) != self.pid:
            self.broken = True
            raise Rejected("Owned client connection identity changed")

    def connect(self, request):
        if self.client is not None or self.broken:
            raise Rejected("Original connection cannot be replaced")
        port, pid = request["port"], request["pid"]
        if type(port) is not int or not 1024 <= port <= 65535 or type(pid) is not int or pid <= 0:
            raise Rejected("Invalid owned client identity")
        if port_owner(port) != pid:
            raise Rejected("Port belongs to another process")
        if self.processes is None:
            import psutil
            self.processes = psutil
        expected = datetime.fromisoformat(request["process_started_at"]).timestamp()
        process = self.processes.Process(pid)
        if abs(process.create_time() - expected) > .002:
            raise Rejected("Owned process was replaced before connection")
        directory = Path(request["artifacts_dir"])
        if not directory.is_absolute() or directory.resolve() != directory or not directory.is_dir():
            raise Rejected("Owned evidence directory required")
        self.artifacts = directory
        if self.client_factory is None:
            sys.path.insert(0, str(HERE / "testpilot"))
            os.environ.update(TC1C_RESPONSE_FORMAT="json", TC1C_LOGGING="false", TC1C_SCREENSHOTS="true",
                              PYTHONDONTWRITEBYTECODE="1", TC1C_CODE_EPF="")
            import testpilot
            self.client_factory = testpilot.Client
        client = self.client_factory()
        try:
            result = self.api(client, "connect", port=port, host="127.0.0.1", version=request["platform_version"])
            if not result or client.connection_id is None:
                raise Rejected("Public TestPilot API did not establish its connection")
        except Exception:
            client.close()
            raise
        self.client, self.pid, self.birth, self.port = client, pid, expected, port
        self.platform_version = request["platform_version"]
        self.connection_id = client.connection_id
        self.identity()
        return {"success": True, "transport": "testclient", "driver": "testpilot",
                "platform_version": request["platform_version"], "connection_id": self.connection_id}

    def wait_until_ready(self, request):
        budget = request.get("startup_timeout_ms", 10000)
        end = min(self.deadline, time.monotonic() + budget / 1000)
        reconnects = 0
        while True:
            windows = self.api(self.client, "get_child_objects", scope="application", check=False)
            if windows.get("ok") and any(row.get("class") == "MainFrame" and row.get("key")
                                         for row in windows.get("children", [])):
                result = self.wait_state({}, {}, max(0, int((end - time.monotonic()) * 1000)))
                return dict(result, startup_reconnections=reconnects)
            remaining = end - time.monotonic()
            if remaining <= 0:
                return {"success": False, "state": "ui_not_ready", "outcome_unknown": False,
                        "startup_reconnections": reconnects}
            desynchronized = (windows.get("code") == "operation_failed"
                              and str(windows.get("error")).startswith("the connection desynchronised after a timeout"))
            if desynchronized:
                if self.snapshots:
                    raise Rejected("TestPilot lost the established connection; no UI action is replayed")
                self.process_identity()
                self.client.close()
                self.client = None
                self.connection_id = None
                self.connect({"port": self.port, "pid": self.pid,
                              "process_started_at": datetime.fromtimestamp(self.birth, timezone.utc).isoformat(),
                              "platform_version": self.platform_version, "artifacts_dir": str(self.artifacts)})
                reconnects += 1
            time.sleep(min(.25, remaining))

    def window(self, *, detect_error=False):
        self.identity()
        active = self.api(self.client, "get_active_window", check=False)
        if not active.get("ok") or not active.get("key"):
            raise Pending("Active window is not readable yet")
        if detect_error and active.get("form_name") == "ErrorWindow":
            raise self.read_application_error(active)
        children = self.api(self.client, "get_child_objects", key=active["key"], check=False)
        if not children.get("ok"):
            raise Pending("Active window children are not readable yet")
        # HomePage hosts multiple independent widgets; none is the active work form.
        forms = ([] if active.get("class") == "HomePage" else
                 [row for row in children.get("children", []) if row.get("class") == "ManagedForm"])
        if len(forms) > 1:
            raise Rejected("Active managed form is ambiguous")
        form = forms[0] if forms else None
        if detect_error and form and form.get("form_name") == "ErrorWindow":
            raise self.read_application_error(form)
        title = (form or {}).get("title") or active.get("title")
        if title is None:
            raise Pending("Active window title is unavailable")
        public = {"id": hashlib.sha256(active["key"].encode()).hexdigest()[:20],
                  "title": title, "form_name": (form or {}).get("form_name"), "url": active.get("url")}
        return active, form, public

    @staticmethod
    def signature(active, form):
        return active["key"], (form or {}).get("key"), (form or {}).get("handle")

    def element(self, form, name, cls=None):
        if not form:
            raise Pending("No managed work form is active")
        # Public find_objects treats wildcard characters as patterns, so require exact results.
        criteria = {"name": name, "root_key": form["key"], "timeout": 0}
        if cls is not None:
            criteria["cls"] = cls
        found = self.api(self.client, "find_objects", **criteria)
        exact = [item for item in found if item.info.get("name") == name]
        if not exact:
            raise Pending("Element is not present yet: " + name)
        if len(exact) != 1:
            raise Rejected("Element is ambiguous: " + name)
        return exact[0]

    def observe_tooltip(self, request):
        name = request.get("element")
        if not isinstance(name, str) or not name.strip() or len(name) > 128:
            raise Rejected("Tooltip observation requires an exact element name")
        snapshot = self.snapshots.get(request.get("snapshot_id"))
        active, form, public = self.window()
        signature = self.signature(active, form)
        if not snapshot or snapshot["signature"] != signature:
            raise Rejected("The snapshot no longer identifies the active form")
        element = self.element(form, name)
        visibility = self.api(element, "is_visible")
        if visibility.get("ok") is not True or visibility.get("visible") is not True:
            raise Rejected("Element is not confirmed visible: " + name)
        result = self.api(element, "get_tooltip")
        text = result.get("tooltip")
        if result.get("ok") is not True or (text is not None and not isinstance(text, str)):
            raise Rejected("Tooltip is unavailable for element: " + name)
        again_active, again_form, _ = self.window()
        if self.signature(again_active, again_form) != signature:
            raise Rejected("Active form changed during tooltip observation")
        return {"success": True, "transport": "testclient", "driver": "testpilot", "window": public,
                "snapshot_id": request["snapshot_id"], "element": name, "tooltip": text, "live_state": True}

    def capture_state(self, request, *, detect_error=False):
        names = request.get("fields", [])
        if (not isinstance(names, list) or len(names) > 16
                or any(not isinstance(name, str) or not 1 <= len(name) <= 128 for name in names)
                or len(set(names)) != len(names)):
            raise Rejected("fields requires up to16 unique exact names")
        active, form, public = self.window(detect_error=detect_error)
        signature = self.signature(active, form)
        values = {}
        for name in names:
            element = self.element(form, name, "EditField")
            value = self.api(element, "get_data_presentation").get("presentation")
            if not isinstance(value, str):
                raise Rejected("Field value is unavailable: " + name)
            values[name] = value
        elements = []
        if request.get("view") == "elements" or request.get("element_states"):
            if form:
                context = self.api(self.client, "get_context", key=form["key"], result_mode="full")
                if context.get("ok") is False or context.get("complete") is False:
                    raise Pending("Managed form context is incomplete")
                elements = context.get("elements", [])
        again_active, again_form, _ = self.window()
        if signature != self.signature(again_active, again_form):
            raise Pending("Active form changed during observation")
        snapshot = "tc-form-" + uuid.uuid4().hex
        result = {"success": True, "transport": "testclient", "driver": "testpilot", "snapshot_id": snapshot,
                  "window": public, "values": values, "elements": elements, "complete": True,
                  "live_state": True, "captured_at": datetime.now(timezone.utc).isoformat()}
        self.snapshots[snapshot] = {"signature": signature, "result": result}
        while len(self.snapshots) > 16:
            del self.snapshots[next(iter(self.snapshots))]
        return result

    def wait_state(self, request, expect, timeout_ms):
        deadline = min(self.deadline, time.monotonic() + timeout_ms / 1000)
        detect_error = request.get("action") == "command" and expect.get("form") != "ErrorWindow"
        attempts = 0
        last = None
        while True:
            attempts += 1
            try:
                last = self.capture_state({"view": "values", "fields": list(expect.get("fields", {})),
                                           "element_states": bool(expect.get("elements"))}, detect_error=detect_error)
                window = last["window"]
                matches = ("window" not in expect or expect["window"] == window["title"])
                matches = matches and ("form" not in expect or expect["form"] == window["form_name"])
                matches = matches and all(last["values"].get(name) == value for name, value in expect.get("fields", {}).items())
                for name, flags in expect.get("elements", {}).items():
                    found = [item for item in last["elements"] if item.get("name") == name]
                    if len(found) > 1:
                        raise Rejected("Ambiguous expected element: " + name)
                    matches = matches and len(found) == 1 and all(found[0].get(key) is value for key, value in flags.items())
                if matches:
                    last["wait"] = {"satisfied": True, "attempts": attempts}
                    return last
            except ApplicationWindowError as failure:
                return {"success": False, "state": "application_error", "message": str(failure),
                        "application_error": failure.observation,
                        "wait": {"satisfied": False, "attempts": attempts}}
            except Pending:
                pass
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                return {"success": False, "state": "condition_timeout", "postcondition_verified": False,
                        "outcome_unknown": False, "last_observation": last, "wait": {"satisfied": False, "attempts": attempts}}
            time.sleep(min(.1, remaining))

    @staticmethod
    def require_identity(step, public):
        if not ("expected_window" in step or "expected_form" in step):
            raise Rejected("An exact window or form identity is required")
        if "expected_window" in step and step["expected_window"] != public["title"]:
            raise Rejected("Active window differs from expected_window")
        if "expected_form" in step and step["expected_form"] != public["form_name"]:
            raise Rejected("Active form differs from expected_form")

    def mutate(self, target, action, **arguments):
        self.dispatched = True
        return self.api(target, action, **arguments)

    @staticmethod
    def verify_fill(result, expected):
        if result.get("ok") is not True or len(result.get("results", [])) != len(expected):
            raise Rejected("Public TestPilot fill did not complete all assigned fields")
        if {entry.get("name") for entry in result["results"]} != set(expected):
            raise Rejected("Public TestPilot fill did not observe every assigned field")
        for entry in result["results"]:
            name = entry.get("name")
            if name not in expected or entry.get("status") != "completed":
                raise Rejected("Unexpected or unfinished filled field")
            if entry.get("verification") == "exact" and (
                    entry.get("value_after") == expected[name]
                    or entry.get("verified") is True and entry.get("presentation") == expected[name]):
                continue
            if entry.get("verification") != "numeric_equivalent":
                raise Rejected("Filled value was not independently observed")
            try:
                normalize = lambda value: Decimal(value.replace("\u00a0", "").replace("\u202f", "").replace(" ", "").replace(",", "."))
                before, after = normalize(expected[name]), normalize(entry["value_after"])
                if not before.is_finite() or not after.is_finite() or before != after:
                    raise ValueError("numeric value differs")
            except (InvalidOperation, ValueError, TypeError):
                raise Rejected("Filled numeric value differs") from None

    def screenshot(self, name):
        if not isinstance(name, str) or not NAME.fullmatch(name):
            raise Rejected("Invalid capture name")
        path = self.artifacts / (name + ".png")
        if path.exists():
            raise Rejected("Capture already exists; never overwrite primary evidence")
        self.identity()
        shot = self.api(self.client, "get_screenshot")
        self.identity()
        if (not shot.png.startswith(b"\x89PNG\r\n\x1a\n") or len(shot.png) > 8 * 1024 * 1024
                or shot.metadata.get("ok") is not True or shot.metadata.get("capture_complete") is not True
                or shot.metadata.get("connection_id") != self.connection_id):
            raise Rejected("Screenshot does not prove complete capture of the owned connection")
        with path.open("xb") as stream:
            stream.write(shot.png)
        artifact = {"path": str(path), "sha256": hashlib.sha256(shot.png).hexdigest(), "metadata": shot.metadata,
                    "pid": self.pid, "process_birth": self.birth, "role": name}
        self.captures.append(artifact)
        return artifact

    def act(self, step):
        self.dispatched = False
        action = step["action"]
        if action == "wait":
            expect = dict(step["expect"])
            if "expected_window" in step:
                expect["window"] = step["expected_window"]
            if "expected_form" in step:
                expect["form"] = step["expected_form"]
            observed = self.wait_state(step, expect, step.get("wait_timeout_ms", 10000))
            observed.update(action=action, action_dispatched=False,
                            postcondition_verified=observed.get("success") is True, outcome_unknown=False)
            return observed
        active, form, public = self.window()
        self.require_identity(step, public)
        detail = {}
        if action == "open":
            link = self.links.get(step.get("navigation_from")) if "navigation_from" in step else step.get("navigation_link")
            if not isinstance(link, str) or not LINK.fullmatch(link):
                raise Rejected("In-base navigation link is unavailable")
            if "denial_message_prefix" in step:
                return self.open_denied(link, step["denial_message_prefix"])
            detail["operation"] = self.mutate(self.client, "execute_command", command=link)
        elif action == "close":
            if not form:
                raise Rejected("Only an owned managed work form can be closed")
            detail["operation"] = self.mutate(self.client, "close_window", key=active["key"])
        elif action == "command":
            element = self.element(form, step["element"], "Button")
            detail["operation"] = self.mutate(element, "click")
        elif action == "input":
            element = self.element(form, step["element"], "EditField")
            self.dispatched = True
            # set_fields is the public atomic field-input/commit route.
            detail["operation"] = self.api(self.client, "set_fields", values={element: step["value"]})
            self.verify_fill(detail["operation"], {step["element"]: step["value"]})
        elif action == "select_value":
            element = self.element(form, step["element"], "EditField")
            remaining = self.deadline - time.monotonic()
            if remaining <= 0:
                raise Pending("Selection budget expired before dispatch")
            arguments = {key: step[key] for key in ("value", "match", "data_type", "choice_table", "max_rows")
                         if key in step}
            choice = self.mutate(element, "select_value", timeout=remaining, **arguments)
            detail["selection"] = choice
            if not (choice.get("ok") is True and choice.get("selected") is True and choice.get("verified") is True):
                return {"success": False, "postcondition_verified": False,
                        "outcome_unknown": choice.get("selection_sent") is True,
                        "action": action, "action_dispatched": self.dispatched, **detail}
        elif action == "activate":
            page = self.element(form, step["element"], "Group")
            if page.info.get("type") != "Page":
                raise Rejected("Expected an exact form page")
            detail["operation"] = self.mutate(page, "activate")
            if detail["operation"].get("ok") is not True:
                raise Rejected("The selected page did not activate")
        elif action == "table_add":
            table = self.element(form, step["table"], "Table")
            added = self.mutate(table, "add_rows", rows=[{"cells": [
                {"column": name, "text": value} for name, value in step["cells"].items()]}])
            if added.get("ok") is not True or added.get("added") != 1 or len(added.get("results", [])) != 1:
                raise Rejected("Exactly one assigned row must be added")
            self.verify_fill(added["results"][0].get("fill", {}), step["cells"])
            detail["table"] = added
        elif action == "table_read":
            table = self.element(form, step["table"], "Table")
            rows = self.mutate(table, "read_rows", columns=step["columns"], max_rows=step.get("max_rows", 50))
            if rows.get("ok") is not True or rows.get("truncated") is True or rows.get("row_count") is None:
                raise Rejected("Table read is incomplete")
            actual = rows.get("rows", [])
            matched = "expect_count" not in step or rows["row_count"] == step["expect_count"]
            if "expect_rows" in step:
                normalize = lambda values: Counter(tuple((key, row.get(key)) for key in step["columns"]) for row in values)
                matched = matched and normalize(actual) == normalize(step["expect_rows"])
            detail["table"] = rows
            if not matched:
                return {"success": False, "postcondition_verified": False, "outcome_unknown": False,
                        "action": action, "action_dispatched": self.dispatched, **detail}
        elif action == "table_select":
            table = self.element(form, step["table"], "Table")
            detail["selection"] = self.select_row(table, step)
        elif action == "sheet_assert":
            field = self.element(form, step["element"], "EditField")
            if field.info.get("type") != "SpreadsheetDocumentField":
                raise Rejected("Expected an actual spreadsheet document field")
            cells, verified = self.observe_sheet(field, step)
            detail["cells"] = cells
            if not verified:
                return {"success": False, "postcondition_verified": False, "outcome_unknown": False,
                        "action": action, "action_dispatched": False, **detail}
        elif action == "capture":
            detail["artifact"] = self.screenshot(step["capture_name"])
        elif action != "wait":
            raise Rejected("Unsupported public TestPilot action")
        observed = self.wait_state(step, step.get("expect", {}), step.get("wait_timeout_ms", 10000))
        if observed.get("success") is True and "save_navigation_as" in step:
            link = observed["window"].get("url")
            if not isinstance(link, str) or not LINK.fullmatch(link) or not link.startswith("e1cib/data/") or "?ref=" not in link:
                raise Rejected("Saved document link was not observed")
            name = step["save_navigation_as"]
            if not NAME.fullmatch(name) or name in self.links:
                raise Rejected("Saved document link identity is invalid or already assigned")
            self.links[name] = link
            detail["saved_navigation"] = {"name": name, "link": link}
        observed.update(action=action, action_dispatched=self.dispatched,
                        postcondition_verified=observed.get("success") is True, outcome_unknown=False, **detail)
        return observed

    def error_window_text(self, window):
        key = window.get("key")
        if not key:
            return None
        fields = self.api(self.client, "find_objects", root_key=key, name="ErrorInfo",
                          cls="Decoration", timeout=0)
        if len(fields) != 1 or fields[0].info.get("name") != "ErrorInfo":
            return None
        text = fields[0].info.get("title")
        return text.strip()[:4096] if isinstance(text, str) and text.strip() else None

    def read_application_error(self, window):
        dialog_text = self.error_window_text(window)
        current = self.api(self.client, "get_current_error", check=False)
        if not current.get("ok"):
            return ApplicationWindowError(dialog_text, None, [])
        description = current.get("error")
        description = description.strip()[:4096] if isinstance(description, str) and description.strip() else None
        details = current.get("details")
        useful = ([line.strip()[:2048] for line in details[:8] if isinstance(line, str) and line.strip()]
                  if isinstance(details, list) else [])
        return ApplicationWindowError(dialog_text, description, useful)

    def open_denied(self, link, prefix):
        operation = self.mutate(self.client, "execute_command", command=link, check=False)
        window = operation.get("window") or {}
        message = None
        if (operation.get("ok") is False and operation.get("code") == "navigation_failed"
                and window.get("form_name") == "ErrorWindow"):
            message = self.error_window_text(window)
        verified = isinstance(message, str) and message.startswith(prefix)
        return {"success": verified, "postcondition_verified": verified, "outcome_unknown": False,
                "action": "open", "action_dispatched": self.dispatched,
                "operation": operation, "denial_message": message}

    def select_row(self, table, step):
        match = step["match"]
        if any("*" in value or "?" in value for value in match.values()):
            raise Rejected("Table selection requires literal matching values")
        rows = self.api(table, "read_rows", columns=list(match), max_rows=step.get("max_rows", 50))
        if rows.get("ok") is not True or rows.get("truncated") is True or rows.get("row_count") != len(rows.get("rows", [])):
            raise Rejected("Table rows are incomplete")
        if "expect_count" in step and rows["row_count"] != step["expect_count"]:
            raise Rejected("Unexpected number of selectable rows")
        if sum(all(row.get(column) == value for column, value in match.items()) for row in rows["rows"]) != 1:
            raise Rejected("Expected one matching row")
        table_key = table.info["key"]
        fields = self.api(self.client, "find_objects", root_key=table_key, cls="EditField", timeout=0)
        columns = {}
        for title in match:
            names = [field.info.get("name") for field in fields
                     if field.info.get("title") == title and field.info.get("key", "").startswith(table_key + ".")
                     and ".Table[" not in field.info["key"][len(table_key):]]
            if len(names) != 1 or not names[0]:
                raise Rejected("Selectable table column identity is ambiguous")
            columns[title] = names[0]
        first = self.mutate(table, "goto_first_row")
        if first.get("ok") is not True:
            raise Rejected("The start of the table could not be positioned")
        moved = self.mutate(table, "goto_row", fields=match)
        if moved.get("ok") is not True or moved.get("found") is not True:
            raise Rejected("The matching row was not positioned")
        observed = {title: self.api(table, "get_cell_text", column=name).get("text")
                    for title, name in columns.items()}
        if observed != match:
            raise Rejected("The positioned row changed")
        return {"row_count": rows["row_count"], "row": observed}

    def observe_sheet(self, field, step):
        deadline = min(self.deadline, time.monotonic() + step.get("wait_timeout_ms", 0) / 1000)
        while True:
            cells = {}
            verified = True
            for area, expected in step["areas"].items():
                value = self.api(field, "get_area_text", area=area, check=False)
                cells[area] = value
                if value.get("ok") is not True or value.get("text") != expected:
                    verified = False
                    break
                if area in step.get("fits", []):
                    bounds = self.api(field, "text_within_area_bounds", area=area, check=False)
                    value["bounds"] = bounds
                    verified = verified and bounds.get("ok") is True and bounds.get("fits") is True
            remaining = deadline - time.monotonic()
            if verified or remaining <= 0:
                return cells, verified
            time.sleep(min(.15, remaining))
            _, current_form, public = self.window()
            self.require_identity(step, public)
            field = self.element(current_form, step["element"], "EditField")
            if field.info.get("type") != "SpreadsheetDocumentField":
                raise Rejected("Spreadsheet field changed while waiting for the preview")

    def dispatch(self, request):
        if request.get("action") == "probe":
            if self.client_factory is None:
                sys.path.insert(0, str(HERE / "testpilot"))
                os.environ.update(TC1C_RESPONSE_FORMAT="json", TC1C_LOGGING="false", TC1C_SCREENSHOTS="true",
                                  PYTHONDONTWRITEBYTECODE="1", TC1C_CODE_EPF="")
                import testpilot
                import PIL
                import yaml
                self.client_factory = testpilot.Client
            return {"success": True, "driver": "testpilot", "public_api": "testpilot.Client"}
        if request.get("action") == "connect":
            return self.connect(request)
        self.identity()
        operation = request.get("operation")
        if operation == "tooltip":
            return self.observe_tooltip(request)
        if operation == "details":
            snapshot = self.snapshots.get(request.get("snapshot_id"))
            if snapshot is None:
                raise Rejected("Original snapshot is unavailable")
            return dict(snapshot["result"], live_state=False)
        if operation == "ready":
            return self.wait_until_ready(request)
        if operation == "observe":
            if request.get("view") == "table":
                raise Rejected("TestPilot table observations use an explicit table_read step")
            return self.capture_state(request)
        if operation not in {"action", "batch"}:
            raise Rejected("Unsupported TestPilot worker operation")
        initial = self.snapshots.get(request.get("snapshot_id"))
        active, form, public = self.window()
        if not initial or initial["signature"] != self.signature(active, form):
            raise Rejected("Initial snapshot changed; no action was dispatched")
        self.require_identity(request, public)
        steps = request.get("steps") if operation == "batch" else [request]
        if not isinstance(steps, list) or not 1 <= len(steps) <= 16:
            raise Rejected("TestPilot packet requires1..16 explicit steps")
        for index, step in enumerate(steps):
            if time.monotonic() >= self.deadline:
                raise Rejected("Operation budget exhausted before another action")
            result = self.act(step)
            result["step_index"] = index
            self.partial.append(result)
            self.dispatched = False
            if not result["success"]:
                unknown = result.get("outcome_unknown") is True
                if unknown:
                    self.broken = True
                response = {"success": False, "postcondition_verified": False, "results": self.partial,
                        "failed_step_index": index, "outcome_unknown": unknown,
                        "action_dispatched": any(row.get("action_dispatched") for row in self.partial), "artifacts": self.captures}
                if result.get("state") == "application_error":
                    response.update(state=result["state"], message=result["message"],
                                    application_error=result["application_error"])
                return response
        return {"success": True, "postcondition_verified": True, "outcome_unknown": False,
                "results": self.partial, "action_dispatched": any(row.get("action_dispatched") for row in self.partial),
                "artifacts": self.captures, "driver": "testpilot", "api_journal": str(self.artifacts)}

    def handle(self, request):
        self.dispatched = False
        self.partial = []
        try:
            seconds = request.get("operation_timeout_s", 25)
            if type(seconds) not in (int, float) or seconds % 1 or not 5 <= seconds <= 300:
                raise Rejected("Invalid operation_timeout_s")
            budget = request.get("startup_timeout_ms", seconds * 1000)
            self.deadline = time.monotonic() + budget / 1000
            return self.dispatch(request)
        except Exception as failure:
            unknown = self.dispatched
            transport = not isinstance(failure, Rejected)
            if unknown or transport:
                self.broken = True
            result = {"success": False, "postcondition_verified": False, "outcome_unknown": unknown,
                      "action_dispatched": unknown or any(row.get("action_dispatched") for row in self.partial),
                      "state": "outcome_unknown" if unknown else "transport_failed" if transport else "rejected",
                      "reason": type(failure).__name__, "results": self.partial, "artifacts": self.captures,
                      "message": str(failure)[:400] if isinstance(failure, Rejected) else "Public TestPilot call failed; inspect saved evidence"}
            if self.artifacts is not None:
                result["api_journal"] = str(self.artifacts)
            return result

    def close(self):
        if self.client is not None:
            self.client.close()  # This connection borrowed the Java-owned process, so only disconnects.


def main():
    worker = Worker()
    try:
        for line in iter(lambda: sys.stdin.buffer.readline(MAX_LINE + 1), b""):
            if len(line) > MAX_LINE or not line.endswith(b"\n"):
                break
            try:
                request = json.loads(line)
                result = worker.handle(request)
            except (ValueError, TypeError):
                result = {"success": False, "state": "rejected", "outcome_unknown": False, "message": "Invalid worker request"}
            data = json.dumps(result, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
            if len(data) > MAX_REPLY:
                worker.broken = True
                data = b'{"success":false,"outcome_unknown":true,"state":"outcome_unknown","message":"Original result exceeds256KiB; inspect API journal"}'
            sys.stdout.buffer.write(data + b"\n")
            sys.stdout.buffer.flush()
    finally:
        worker.close()


if __name__ == "__main__":
    main()

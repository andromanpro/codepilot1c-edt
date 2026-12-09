# SPDX-License-Identifier: AGPL-3.0-only
"""Public API fakes exercise the same owned TestPilot worker without a desktop."""
from datetime import datetime, timezone
import importlib.util
import ast
import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import re
from types import SimpleNamespace
import unittest
from unittest.mock import patch

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / "bundles/com.codepilot1c.core/resources/test-client"
spec = importlib.util.spec_from_file_location("testpilot_owned_worker", BASE / "testpilot_worker.py")
worker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(worker)
DOCUMENT = "Document.Purchase.Form.Object"
PRINT = "CommonForm.Print"


class Element:
    def __init__(self, client, name, cls):
        self.client = client
        self.info = {"name": name, "class": cls, "key": "element-" + name, "handle": "h-" + name,
                     "type": "SpreadsheetDocumentField" if name == "PrintSheet" else "InputField"}

    def call(self, action, **arguments):
        return self.client.element_call(self, action, arguments)


class Client:
    def __init__(self):
        self.connection_id = None
        self.form_name = DOCUMENT
        self.window_key = "window-document"
        self.form_key = "form-document"
        self.title = "New purchase"
        self.url = ""
        self.values = {"Total": "0"}
        self.rows = []
        self.effects = 0
        self.connects = 0
        self.closed = 0
        self.transport_loss = False
        self.postcondition_loss = False
        self.ambiguous = False
        self.truncated = False
        self.saved_link = "e1cib/data/Document.Purchase?ref=owned-reference"
        self.cells = {"R4C8": "378,00", "R4C1": "Synthetic item"}
        self.fits = True
        self.unknown_screenshot = False
        self.selection_failure = None
        self.selectors = []
        self.denial = None
        self.calculation_error = None
        self.current_application_error = None
        self.error_in_active_window = False
        self.current_row = None
        self.missing_element = None
        self.hidden_element = None

    def call(self, action, **arguments):
        if action == "connect":
            self.connects += 1
            self.connection_id = "owned-connection"
            return "connected, synthetic session"
        if action == "get_active_window":
            if self.postcondition_loss and self.effects:
                raise OSError("read failed after the action")
            window = {"ok": True, "key": self.window_key, "title": self.title, "url": self.url}
            if self.error_in_active_window and self.form_name == "ErrorWindow":
                window["form_name"] = self.form_name
            return window
        if action == "get_child_objects":
            if arguments.get("scope") == "application":
                return {"ok": True, "children": [{"class": "MainFrame", "key": "main"}]}
            forms = [{"class": "ManagedForm", "key": self.form_key, "handle": "form-handle",
                      "title": self.title, "form_name": self.form_name}] if self.form_name else []
            return {"ok": True, "children": forms}
        if action == "execute_command":
            self.effects += 1
            if self.denial:
                return {"ok": False, "code": "navigation_failed",
                        "window": {"key": "error-window", "form_name": "ErrorWindow"}}
            self.form_name, self.form_key, self.window_key = DOCUMENT, "opened-document", "document-frame"
            self.title = "Purchase with a dynamic caption"
            self.url = arguments["command"] if "?ref=" in arguments["command"] else ""
            return {"ok": True}
        if action == "close_window":
            self.effects += 1
            if self.form_name == PRINT:
                self.form_name, self.title, self.url = DOCUMENT, "Purchase after save", self.saved_link
                self.form_key, self.window_key = "form-document", "window-document"
            else:
                self.form_name, self.title, self.url = None, "ERP", ""
                self.window_key, self.form_key = "main", None
            return {"ok": True}
        if action == "get_context":
            return {"ok": True, "complete": True,
                    "elements": [{"name": "Calculate", "visible": True, "enabled": True, "readonly": False}]}
        if action == "get_current_error":
            return self.current_application_error or {"ok": True, "error": None, "details": []}
        if action == "get_screenshot":
            return SimpleNamespace(png=b"\x89PNG\r\n\x1a\nsynthetic-image",
                metadata={"ok": True, "capture_complete": True,
                          "connection_id": "foreign" if self.unknown_screenshot else self.connection_id})
        raise AssertionError(action)

    def find_objects(self, **criteria):
        if criteria.get("root_key") == "element-Lines" and "name" not in criteria:
            column = Element(self, "DocumentColumn", "EditField")
            column.info.update(title="Document", key="element-Lines.DocumentColumn")
            return [column]
        if criteria.get("root_key") in ("error-window", "error-form"):
            message = Element(self, "ErrorInfo", "Decoration")
            message.info["title"] = self.denial or self.calculation_error
            return [message] if message.info["title"] else []
        element = Element(self, criteria["name"], criteria.get("cls", "EditField"))
        if criteria["name"] == self.missing_element:
            return []
        return [element, element] if self.ambiguous else [element]

    def element_call(self, element, action, arguments):
        name = element.info["name"]
        if action == "is_visible":
            return {"ok": True, "visible": name != self.hidden_element, "target_check": "present"}
        if action == "get_tooltip":
            return {"ok": True, "tooltip": self.values.get(name)}
        if action == "get_data_presentation":
            return {"ok": True, "presentation": self.values.get(name, "0")}
        if action == "select_value":
            self.effects += 1
            self.selectors.append(arguments)
            if self.selection_failure is not None:
                return self.selection_failure
            self.values[name] = "Purchase 001 from 09.10.2023"
            return {"ok": True, "selected": True, "verified": True, "selection_sent": True}
        if action == "click":
            self.effects += 1
            if self.transport_loss:
                raise OSError("lost acknowledgement")
            if name == "Calculate":
                if self.calculation_error is None:
                    self.values["Total"] = "378"
                else:
                    self.form_name, self.form_key, self.window_key = "ErrorWindow", "error-form", "error-window"
                    self.title = "1C:Enterprise"
            if name == "Save":
                self.title, self.url = "Purchase 0001 at dynamic time", self.saved_link
            if name == "Print":
                self.form_name, self.form_key, self.window_key = PRINT, "print-form", "print-window"
                self.title, self.url = "Print", ""
            return {"ok": True}
        if action == "add_rows":
            self.effects += 1
            cells = {entry["column"]: entry["text"] for entry in arguments["rows"][0]["cells"]}
            self.rows.append(cells)
            return {"ok": True, "added": 1, "results": [{"fill": fill(cells)}]}
        if action == "read_rows":
            return {"ok": True, "rows": list(reversed(self.rows)), "row_count": len(self.rows), "truncated": self.truncated}
        if action == "goto_first_row":
            self.effects += 1
            self.current_row = self.rows[0]
            return {"ok": True}
        if action == "goto_row":
            self.effects += 1
            self.current_row = next(row for row in self.rows if row == arguments["fields"])
            return {"ok": True, "found": True}
        if action == "get_cell_text":
            return {"ok": True, "text": self.current_row["Document"]}
        if action == "get_area_text":
            return {"ok": True, "text": self.cells[arguments["area"]]}
        if action == "text_within_area_bounds":
            return {"ok": True, "fits": self.fits}
        raise AssertionError(action)

    def set_fields(self, values):
        result = {}
        for element, value in values.items():
            result[element.info["name"]] = value
            self.values[element.info["name"]] = value
        self.effects += 1
        return fill(result)

    def close(self):
        self.closed += 1
        self.connection_id = None


def fill(values):
    return {"ok": True, "results": [{"name": name, "status": "completed", "value_after": value,
                                    "verified": True, "verification": "exact"} for name, value in values.items()]}


class TestPilotWorkerTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.output = Path(self.folder.name).resolve()
        self.client = Client()
        self.birth = datetime(2026, 11, 16, tzinfo=timezone.utc).timestamp()
        self.process = SimpleNamespace(is_running=lambda: True, create_time=lambda: self.birth)
        self.api = worker.Worker(client_factory=lambda: self.client, processes=SimpleNamespace(Process=lambda pid: self.process))
        owner = patch.object(worker, "port_owner", return_value=42)
        owner.start()
        self.addCleanup(owner.stop)
        self.connection = {"action": "connect", "port": 8922, "pid": 42, "platform_version": "8.3.27.2342",
                           "process_started_at": "2026-11-16T00:00:00Z", "artifacts_dir": str(self.output)}
        self.assertTrue(self.api.handle(self.connection)["success"])

    def packet(self, steps):
        initial = self.api.handle({"operation": "observe", "view": "windows"})
        return {"operation": "batch", "action": "batch", "driver": "testpilot", "snapshot_id": initial["snapshot_id"],
                "expected_window": initial["window"]["title"], "steps": steps}

    def command(self, **changes):
        return {"action": "command", "element": "Calculate", "expected_form": DOCUMENT,
                "expect": {"fields": {"Total": "378"}}, "wait_timeout_ms": 0, **changes}

    def test_public_localized_connection_is_bound_to_the_existing_owned_process(self):
        self.assertEqual(self.client.connects, 1)
        self.assertEqual(self.api.connection_id, "owned-connection")
        self.assertFalse(self.api.handle(self.connection)["success"])
        self.assertEqual(self.client.connects, 1)

    def test_tooltip_returns_full_text_from_the_exact_visible_element(self):
        path = "C:/" + "длинная папка/" * 12 + "Проверяемая база 1С"
        self.client.values["VerifiedDatabase"] = path
        initial = self.api.handle({"operation": "observe", "view": "windows"})
        reply = self.api.handle({"operation": "tooltip", "snapshot_id": initial["snapshot_id"],
                                 "element": "VerifiedDatabase"})
        self.assertTrue(reply["success"])
        self.assertEqual(reply["tooltip"], path)
        self.assertEqual(reply["element"], "VerifiedDatabase")
        self.assertEqual(reply["snapshot_id"], initial["snapshot_id"])
        self.assertEqual(self.client.effects, 0)

    def test_tooltip_refuses_absent_hidden_and_stale_targets(self):
        initial = self.api.handle({"operation": "observe", "view": "windows"})
        request = {"operation": "tooltip", "snapshot_id": initial["snapshot_id"], "element": "VerifiedDatabase"}
        self.client.missing_element = request["element"]
        absent = self.api.handle(request)
        self.assertFalse(absent["success"])
        self.assertIn("VerifiedDatabase", absent["message"])
        self.client.missing_element = None
        self.client.hidden_element = request["element"]
        hidden = self.api.handle(request)
        self.assertFalse(hidden["success"])
        self.assertIn("not confirmed visible", hidden["message"])
        self.client.window_key = "another-window"
        stale = self.api.handle(request)
        self.assertFalse(stale["success"])
        self.assertIn("snapshot", stale["message"])
        self.assertEqual(self.client.effects, 0)

    def test_read_only_startup_can_reconnect_to_the_same_owned_process_after_desync(self):
        original = self.client.call

        def losing_startup_read(action, **arguments):
            if action == "get_child_objects" and arguments.get("scope") == "application":
                return {"ok": False, "code": "operation_failed",
                        "error": "the connection desynchronised after a timeout: waiting for startup"}
            return original(action, **arguments)

        self.client.call = losing_startup_read
        replacement = Client()
        self.api.client_factory = lambda: replacement
        receipt = self.api.handle({"operation": "ready", "startup_timeout_ms": 3000})
        self.assertTrue(receipt["success"], receipt)
        self.assertEqual(receipt["startup_reconnections"], 1)
        self.assertEqual(self.client.closed, 1)
        self.assertEqual(replacement.connects, 1)
        self.assertEqual(self.client.effects + replacement.effects, 0)

    def test_startup_never_reconnects_after_publishing_an_observation(self):
        self.packet([self.command()])
        with patch.object(self.client, "call", return_value={
                "ok": False, "code": "operation_failed", "error": "the connection desynchronised after a timeout"}):
            receipt = self.api.handle({"operation": "ready", "startup_timeout_ms": 3000})
        self.assertFalse(receipt["success"])
        self.assertFalse(receipt["action_dispatched"])
        self.assertEqual(self.client.closed, 0)
        self.assertEqual(self.client.connects, 1)

    def test_unknown_snapshot_never_dispatches(self):
        request = self.packet([self.command()])
        request["snapshot_id"] = "foreign"
        result = self.api.handle(request)
        self.assertFalse(result["success"])
        self.assertFalse(result["outcome_unknown"])
        self.assertEqual(self.client.effects, 0)

    def test_replaced_form_instance_never_dispatches(self):
        request = self.packet([self.command()])
        self.client.form_key = "another-document-instance"
        self.assertFalse(self.api.handle(request)["success"])
        self.assertEqual(self.client.effects, 0)

    def test_wrong_assigned_form_never_dispatches(self):
        result = self.api.handle(self.packet([self.command(expected_form="Document.Foreign.Form.Object")]))
        self.assertFalse(result["success"])
        self.assertEqual(self.client.effects, 0)

    def test_command_uses_full_form_identity_with_a_dynamic_caption(self):
        self.client.title = "Variable document number and time"
        result = self.api.handle(self.packet([self.command()]))
        self.assertTrue(result["success"])
        self.assertTrue(result["postcondition_verified"])
        self.assertEqual(self.client.effects, 1)

    def test_reference_selection_transfers_exact_columns_and_checks_accepted_value(self):
        match = {"Number": "001", "Date": "09.10.2023"}
        step = {"action": "select_value", "element": "Order", "expected_form": DOCUMENT, "match": match,
                "expect": {"fields": {"Order": "Purchase 001 from 09.10.2023"}}, "wait_timeout_ms": 0}
        result = self.api.handle(self.packet([step]))
        self.assertTrue(result["postcondition_verified"])
        self.assertEqual(self.client.selectors[0]["match"], match)
        self.assertGreater(self.client.selectors[0]["timeout"], 0)

    def test_date_edit_mask_can_differ_from_the_independently_verified_presentation(self):
        expected = {"Date": "12.10.2023 0:00:00"}
        result = fill(expected)
        result["results"][0].update(value_after="12.10.2023  0:00:00", presentation=expected["Date"])
        self.api.verify_fill(result, expected)
        result["results"][0]["presentation"] = "11.10.2023 0:00:00"
        with self.assertRaises(worker.Rejected):
            self.api.verify_fill(result, expected)

    def test_unconfirmed_selection_stops_the_batch_and_does_not_repeat_an_unknown_action(self):
        self.client.selection_failure = {"ok": False, "selected": None, "verified": False, "selection_sent": True}
        step = {"action": "select_value", "element": "Order", "expected_form": DOCUMENT, "value": "001",
                "expect": {"fields": {"Order": "Purchase 001 from 09.10.2023"}}}
        request = self.packet([step, self.command()])
        result = self.api.handle(request)
        self.assertFalse(result["postcondition_verified"])
        self.assertTrue(result["outcome_unknown"])
        self.assertEqual(self.client.effects, 1)
        self.assertFalse(self.api.handle(request)["success"])
        self.assertEqual(self.client.effects, 1)

    def test_exact_table_position_is_observed_and_duplicate_rows_refuse_before_navigation(self):
        self.client.rows = [{"Document": "Sample 001"}]
        step = {"action": "table_select", "table": "Lines", "expected_form": DOCUMENT,
                "match": {"Document": "Sample 001"}, "expect": {"form": DOCUMENT}}
        result = self.api.handle(self.packet([step]))
        self.assertTrue(result["postcondition_verified"])
        self.assertEqual(result["results"][0]["selection"]["row"], {"Document": "Sample 001"})
        self.client.rows.append({"Document": "Sample 001"})
        effects = self.client.effects
        self.assertFalse(self.api.handle(self.packet([step]))["success"])
        self.assertEqual(self.client.effects, effects)

    def test_navigation_denial_requires_the_actual_dialog_and_matching_text(self):
        step = {"action": "open", "expected_form": DOCUMENT, "navigation_link": self.client.saved_link,
                "denial_message_prefix": "Access denied", "expect": {"form": "ErrorWindow"}}
        self.client.denial = "Other error"
        self.assertFalse(self.api.handle(self.packet([step]))["success"])
        self.client.denial = "Access denied for this document"
        result = self.api.handle(self.packet([step]))
        self.assertTrue(result["postcondition_verified"])
        self.assertEqual(result["results"][0]["denial_message"], self.client.denial)

    def test_lost_mutation_acknowledgement_is_unknown_and_cannot_be_replayed(self):
        request = self.packet([self.command()])
        self.client.transport_loss = True
        result = self.api.handle(request)
        self.assertTrue(result["outcome_unknown"])
        self.assertTrue(self.api.broken)
        self.api.handle(request)
        self.assertEqual(self.client.effects, 1)

    def test_lost_postcondition_read_after_a_mutation_is_unknown(self):
        request = self.packet([self.command()])
        self.client.postcondition_loss = True
        result = self.api.handle(request)
        self.assertTrue(result["outcome_unknown"])
        self.assertEqual(self.client.effects, 1)

    def test_numeric_postcondition_failure_stops_the_later_save(self):
        result = self.api.handle(self.packet([self.command(expect={"fields": {"Total": "999"}}),
            self.command(element="Save")]))
        self.assertFalse(result["success"])
        self.assertFalse(result["outcome_unknown"])
        self.assertEqual(self.client.effects, 1)
        self.assertEqual(result["failed_step_index"], 0)

    def test_unexpected_error_window_stops_after_click_and_returns_the_actual_message(self):
        self.client.calculation_error = "Поле объекта недоступно для записи (Документы)"
        request = self.packet([self.command(wait_timeout_ms=15000), self.command(element="Save")])
        with patch.object(worker.time, "sleep") as sleep:
            result = self.api.handle(request)
        sleep.assert_not_called()
        self.assertFalse(result["success"])
        self.assertTrue(result["action_dispatched"])
        self.assertEqual(result["state"], "application_error")
        self.assertEqual(result["message"], self.client.calculation_error)
        self.assertEqual(result["application_error"], {"form": "ErrorWindow", "message_available": True,
                                                       "dialog_text": self.client.calculation_error})
        self.assertEqual(result["results"][0]["wait"]["attempts"], 1)
        self.assertEqual(self.client.effects, 1)

    def test_unexpected_error_prefers_the_client_description_to_the_generic_dialog(self):
        self.client.calculation_error = "К сожалению, возникла непредвиденная ситуация"
        self.client.current_application_error = {"ok": True,
            "error": "Поле объекта недоступно для записи (Документы)",
            "details": ["ОбщийМодуль.Проверка.Модуль(61)"]}
        result = self.api.handle(self.packet([self.command()]))
        self.assertEqual(result["message"], self.client.current_application_error["error"])
        self.assertEqual(result["application_error"]["dialog_text"], self.client.calculation_error)
        self.assertEqual(result["application_error"]["details"], self.client.current_application_error["details"])
        self.assertEqual(self.client.effects, 1)

    def test_error_window_without_text_has_a_distinct_failure_state(self):
        self.client.calculation_error = ""
        self.client.error_in_active_window = True
        result = self.api.handle(self.packet([self.command()]))
        self.assertEqual(result["state"], "application_error")
        self.assertFalse(result["application_error"]["message_available"])
        self.assertEqual(result["results"][0]["wait"]["attempts"], 1)

    def test_explicitly_expected_error_window_can_still_be_asserted(self):
        self.client.calculation_error = "Expected fixture error"
        result = self.api.handle(self.packet([self.command(expect={"form": "ErrorWindow"})]))
        self.assertTrue(result["success"])
        self.assertEqual(result["results"][0]["window"]["form_name"], "ErrorWindow")

    def test_home_page_is_a_window_even_with_multiple_embedded_forms(self):
        original = self.client.call

        def homepage(action, **arguments):
            if action == "get_active_window":
                return {"ok": True, "class": "HomePage", "title": "Home", "key": "home"}
            if action == "get_child_objects":
                return {"ok": True, "children": [
                    {"class": "ManagedForm", "title": "Tasks", "form_name": "Tasks", "key": "task"},
                    {"class": "ManagedForm", "title": "News", "form_name": "News", "key": "news"},
                ]}
            return original(action, **arguments)

        with patch.object(self.client, "call", side_effect=homepage):
            state = self.api.capture_state({"view": "windows"})
        self.assertEqual(state["window"]["title"], "Home")
        self.assertIsNone(state["window"]["form_name"])
        self.assertEqual(self.client.effects, 0)

    def test_ambiguous_element_does_not_dispatch(self):
        request = self.packet([self.command()])
        self.client.ambiguous = True
        result = self.api.handle(request)
        self.assertFalse(result["success"])
        self.assertFalse(result["outcome_unknown"])
        self.assertEqual(self.client.effects, 0)

    def test_saved_link_is_observed_and_reused_inside_the_original_attempt(self):
        steps = [self.command(element="Save", expect={"form": DOCUMENT}, save_navigation_as="saved"),
                 {"action": "close", "expected_form": DOCUMENT, "expect": {"window": "ERP"}},
                 {"action": "open", "expected_window": "ERP", "navigation_from": "saved", "expect": {"form": DOCUMENT}}]
        result = self.api.handle(self.packet(steps))
        self.assertTrue(result["success"])
        self.assertEqual(self.client.url, self.client.saved_link)
        self.assertEqual(result["results"][0]["saved_navigation"]["link"], self.client.saved_link)

    def test_external_or_missing_navigation_never_dispatches(self):
        for changes in [{"navigation_link": "https://example.test/"}, {"navigation_from": "missing"}]:
            with self.subTest(changes=changes):
                result = self.api.handle(self.packet([{"action": "open", "expected_form": DOCUMENT,
                                                      "expect": {"form": DOCUMENT}, **changes}]))
                self.assertFalse(result["success"])
                self.assertEqual(self.client.effects, 0)

    def test_exact_table_write_is_verified_and_unordered_read_checks_all_rows(self):
        first, second = {"Item": "A", "Quantity": "2"}, {"Item": "B", "Quantity": "3"}
        steps = [{"action": "table_add", "table": "Lines", "cells": row,
                  "expected_form": DOCUMENT, "expect": {"form": DOCUMENT}} for row in [first, second]]
        steps.append({"action": "table_read", "table": "Lines", "columns": ["Item", "Quantity"],
                      "expected_form": DOCUMENT, "expect_count": 2, "expect_rows": [first, second]})
        self.assertTrue(self.api.handle(self.packet(steps))["success"])

    def test_truncated_table_result_never_passes_the_independent_assertion(self):
        self.client.truncated = True
        step = {"action": "table_read", "table": "Lines", "columns": ["Item"], "expected_form": DOCUMENT, "expect_count": 0}
        self.assertFalse(self.api.handle(self.packet([step]))["success"])

    def test_spreadsheet_assertion_uses_edit_field_class_and_real_spreadsheet_type(self):
        self.client.form_name = PRINT
        step = {"action": "sheet_assert", "element": "PrintSheet", "expected_form": PRINT,
                "areas": {"R4C8": "378,00", "R4C1": "Synthetic item"}, "fits": ["R4C1"]}
        self.assertTrue(self.api.handle(self.packet([step]))["success"])
        self.client.fits = False
        self.assertFalse(self.api.handle(self.packet([step]))["success"])

    def test_capture_retains_primary_png_and_refuses_overwrite(self):
        step = {"action": "capture", "capture_name": "calculated", "expected_form": DOCUMENT}
        result = self.api.handle(self.packet([step]))
        self.assertTrue(result["success"])
        original = (self.output / "calculated.png").read_bytes()
        self.assertFalse(self.api.handle(self.packet([step]))["success"])
        self.assertEqual((self.output / "calculated.png").read_bytes(), original)

    def test_capture_from_another_connection_is_rejected_without_writing_a_png(self):
        self.client.unknown_screenshot = True
        result = self.api.handle(self.packet([{"action": "capture", "capture_name": "wrong", "expected_form": DOCUMENT}]))
        self.assertFalse(result["success"])
        self.assertFalse((self.output / "wrong.png").exists())

    def test_pid_reuse_prevents_another_public_action(self):
        request = self.packet([self.command()])
        self.birth += 2
        result = self.api.handle(request)
        self.assertFalse(result["success"])
        self.assertEqual(self.client.effects, 0)

    def test_public_api_events_are_saved_before_assertion_and_disconnect_preserves_them(self):
        result = self.api.handle(self.packet([self.command(expect={"fields": {"Total": "999"}})]))
        self.assertFalse(result["success"])
        events = [json.loads(path.read_text(encoding="utf-8")) for path in sorted(self.output.glob("event-*.json"))]
        self.assertTrue(any(event["action"] == "click" and event["result"]["ok"] for event in events))
        self.assertTrue(all(event["elapsed_ms"] >= 0 for event in events))
        self.api.close()
        self.assertEqual(self.client.closed, 1)
        self.assertEqual(len(list(self.output.glob("event-*.json"))), len(events))

    def test_numeric_fill_allows_only_a_reported_and_equal_numeric_equivalent(self):
        result = {"ok": True, "results": [{"name": "Quantity", "status": "completed",
                  "verification": "numeric_equivalent", "value_after": "2,000"}]}
        worker.Worker.verify_fill(result, {"Quantity": "2"})
        result["results"][0]["value_after"] = "3,000"
        with self.assertRaises(worker.Rejected):
            worker.Worker.verify_fill(result, {"Quantity": "2"})

    def test_duplicated_fill_does_not_prove_the_missing_field(self):
        result = fill({"A": "1"})
        result["results"] *= 2
        with self.assertRaises(worker.Rejected):
            worker.Worker.verify_fill(result, {"A": "1", "B": "2"})

    def test_wait_repeats_only_observations_until_the_assigned_form_is_readable(self):
        self.api.deadline = worker.time.monotonic() + 5
        expected = {"success": True, "window": {"title": "Later", "form_name": PRINT}, "values": {}, "elements": []}
        with patch.object(self.api, "capture_state", side_effect=[worker.Pending("opening"), expected]), \
                patch.object(worker.time, "sleep"):
            result = self.api.act({"action": "wait", "expected_form": PRINT, "expect": {"form": PRINT}})
        self.assertTrue(result["success"])
        self.assertFalse(result["action_dispatched"])
        self.assertEqual(self.client.effects, 0)


class PackagedContractTests(unittest.TestCase):
    def test_windows_shutdown_timeout_does_not_expose_client_arguments(self):
        desktop_spec = importlib.util.spec_from_file_location(
            "testpilot_windows", BASE / "testpilot/_desktop_windows.py")
        desktop = importlib.util.module_from_spec(desktop_spec)
        desktop_spec.loader.exec_module(desktop)
        client = desktop.IsolatedProcess.__new__(desktop.IsolatedProcess)
        client.args = ["C:/fixture/1cv8c.exe", "/Psynthetic-credential"]
        client.process = object()
        client.returncode = None
        windows = {
            "pywintypes": SimpleNamespace(error=OSError),
            "win32api": SimpleNamespace(),
            "win32event": SimpleNamespace(WaitForSingleObject=lambda *_: 258),
            "win32job": SimpleNamespace(
                TerminateJobObject=lambda *_: None,
                QueryInformationJobObject=lambda *_: {"ActiveProcesses": 1},
                JobObjectBasicAccountingInformation=1),
        }
        with patch.dict(sys.modules, windows):
            with self.assertRaises(subprocess.TimeoutExpired) as process_timeout:
                client.wait(timeout=1)
            client.process = None
            client.job = object()
            with patch.object(desktop.time, "monotonic", side_effect=[0, 11]):
                with self.assertRaises(subprocess.TimeoutExpired) as job_timeout:
                    client.close()
        for failure in (process_timeout.exception, job_timeout.exception):
            self.assertEqual("1cv8c.exe", failure.cmd)
            self.assertNotIn("synthetic-credential", str(failure))

    def properties(self):
        source = (ROOT / "bundles/com.codepilot1c.core/src/com/codepilot1c/core/edt/development/TestPilotActionContract.java").read_text(encoding="utf-8")
        literal = re.search(r'PROPERTIES = JsonParser.parseString\("""\n(.*?)\n\s*"""\)', source, re.S).group(1)
        decoded = json.loads('"' + literal.replace('"', '\\"').replace('\n', '\\n') + '"')
        return json.loads(decoded)

    def test_property_fragment_is_strict_json_with_effective_navigation_and_cell_patterns(self):
        import jsonschema
        schema = {"type": "object", "properties": self.properties(), "additionalProperties": False}
        jsonschema.Draft202012Validator.check_schema(schema)
        validator = jsonschema.Draft202012Validator(schema)
        validator.validate({"navigation_link": "e1cib/data/Document.Purchase", "areas": {"R4C8": "378,00"}})
        self.assertFalse(validator.is_valid({"navigation_link": "e1cib/data/Document.Purchase bad"}))
        self.assertFalse(validator.is_valid({"areas": {"A1:B4": "range"}}))

    def test_pinned_public_api_source_manifest_matches_every_packaged_file(self):
        folder = BASE / "testpilot"
        source = json.loads((folder / "SOURCE.json").read_text(encoding="utf-8"))
        files = {path.name for path in folder.iterdir() if path.is_file() and path.name != "SOURCE.json"}
        self.assertEqual(files, set(source["files"]))
        for name, digest in source["files"].items():
            self.assertEqual(digest, hashlib.sha256((folder / name).read_bytes()).hexdigest(), name)
            if name.endswith(".py"):
                compile((folder / name).read_bytes(), name, "exec")
        self.assertEqual(source["public_entry"], "testpilot.Client")

    def test_python_dispatcher_and_java_action_contract_expose_the_same_names(self):
        java = (ROOT / "bundles/com.codepilot1c.core/src/com/codepilot1c/core/edt/development/TestPilotActionContract.java").read_text(encoding="utf-8")
        actions = set(re.findall(r'Map.entry\("([a-z_]+)", new Action', java))
        tree = ast.parse((BASE / "testpilot_worker.py").read_text(encoding="utf-8"))
        method = next(node for node in ast.walk(tree) if isinstance(node, ast.FunctionDef) and node.name == "act")
        python = {other.value for node in ast.walk(method) if isinstance(node, ast.Compare)
                  and isinstance(node.left, ast.Name) and node.left.id == "action"
                  for other in node.comparators if isinstance(other, ast.Constant) and isinstance(other.value, str)}
        self.assertEqual(actions, python)


if __name__ == "__main__":
    unittest.main(verbosity=2)

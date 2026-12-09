import json
from pathlib import Path
import tempfile
import unittest
from mock_provider import completion, EXPECTED_SOURCE, FILE_PATH, MODEL, DELIVERY_MARKER, with_accounting, accounting_responses


class MockProviderTest(unittest.TestCase):
    def bsp_messages(self):
        return [{"role": "user", "content": "BSP_API_NATIVE_FIXTURE|ParentERP|УправлениеПечатью|НужноПечататьМакет"}]

    def bsp_reply(self, messages, data):
        response = completion({"model": MODEL, "messages": messages})["choices"][0]
        call = response["message"]["tool_calls"][0]
        messages.extend([response["message"], {"role": "tool", "tool_call_id": call["id"],
                                               "content": json.dumps({"ok": True, "data": json.dumps(data)})}])
        return call

    def test_bsp_fixture_reads_pinned_knowledge_actual_metadata_and_public_method(self):
        messages = self.bsp_messages()
        calls = [self.bsp_reply(messages, {}) for _ in range(2)]
        calls.append(self.bsp_reply(messages, {"items": [{"name": "НужноПечататьМакет", "export": True}]}))
        calls.extend(self.bsp_reply(messages, {}) for _ in range(2))
        self.assertEqual(["skill", "edt_metadata_details", "bsl_module_exports", "bsl_get_method_body", "read_file"],
                         [call["function"]["name"] for call in calls])
        self.assertEqual("references/print-reports.md", json.loads(calls[0]["function"]["arguments"])["resource"])
        self.assertEqual("НужноПечататьМакет", json.loads(calls[3]["function"]["arguments"])["name"])
        self.assertEqual("stop", completion({"model": MODEL, "messages": messages})["choices"][0]["finish_reason"])

    def test_bsp_fixture_asks_architect_after_an_actual_missing_export(self):
        messages = self.bsp_messages()
        for _ in range(2):
            self.bsp_reply(messages, {})
        self.bsp_reply(messages, {"items": []})
        response = completion({"model": MODEL, "messages": messages})["choices"][0]
        call = response["message"]["tool_calls"][0]["function"]
        self.assertEqual("ask_architect", call["name"])
        question = json.loads(call["arguments"])
        self.assertEqual("missing_information", question["reason"])
        self.assertIn("УправлениеПечатью.НужноПечататьМакет", question["question"])

    def test_bsp_fixture_does_not_accept_an_unexported_matching_name(self):
        messages = self.bsp_messages()
        for _ in range(2):
            self.bsp_reply(messages, {})
        self.bsp_reply(messages, {"items": [{"name": "НужноПечататьМакет", "export": False}]})
        response = completion({"model": MODEL, "messages": messages})["choices"][0]
        self.assertEqual("ask_architect", response["message"]["tool_calls"][0]["function"]["name"])

    def test_bsp_fixture_preserves_a_native_tool_refusal(self):
        messages = self.bsp_messages() + [{"role": "tool", "tool_call_id": "bsp-skill", "content": json.dumps({"ok": False})}]
        with self.assertRaisesRegex(ValueError, "tool failed"):
            completion({"model": MODEL, "messages": messages})

    def test_native_dcs_fixture_validates_each_mutation_and_reads_the_result(self):
        messages = [{"role": "user", "content": "DCS_NATIVE_FIXTURE|Extension|DataProcessor.Owner"}]
        names = []
        for index in range(9):
            response = completion({"model": MODEL, "messages": messages})["choices"][0]
            call = response["message"]["tool_calls"][0]
            arguments = json.loads(call["function"]["arguments"])
            names.append(call["function"]["name"])
            self.assertEqual("Extension", arguments["project"])
            if call["id"].endswith("execute"):
                self.assertEqual("issued-" + str(index - 1), arguments["validation_token"])
            content = {"ok": True, "data": json.dumps({"valid": True, "validationToken": "issued-" + str(index)})}
            messages.extend([response["message"], {"role": "tool", "tool_call_id": call["id"], "content": json.dumps(content)}])
        self.assertEqual(["edt_validate_request", "dcs_manage"] * 4 + ["dcs_manage"], names)
        self.assertEqual("get_summary", arguments["command"])
        self.assertEqual("stop", completion({"model": MODEL, "messages": messages})["choices"][0]["finish_reason"])

    def test_native_ui_fixture_dispatches_one_exact_assigned_case_then_returns_for_review(self):
        arguments = {"case_name": "native-ui", "idempotency_key": "positive",
                     "steps": [{"action": "wait", "expected_window": "", "expect": {"window": ""}}]}
        messages = [{"role": "user", "content": "UI_NATIVE_FIXTURE|" + json.dumps(arguments)}]
        first = completion({"model": MODEL, "messages": messages})["choices"][0]
        call = first["message"]["tool_calls"][0]
        self.assertEqual("edt_ui_run", call["function"]["name"])
        self.assertEqual(arguments, json.loads(call["function"]["arguments"]))
        messages.extend([first["message"], {"role": "tool", "tool_call_id": call["id"],
                                            "content": json.dumps({"ok": False, "data": "Expected negative result"})}])
        final = completion({"model": MODEL, "messages": messages})["choices"][0]
        self.assertEqual("stop", final["finish_reason"])
        self.assertIn("architect must verify", final["message"]["content"])

    def test_native_adoption_uses_issued_tokens_and_host_supplied_project_arguments(self):
        messages = [{"role": "user", "content": "ADOPT_NATIVE_FIXTURE|Catalog.Items"}]
        observed = []
        for index in range(4):
            response = completion({"model": MODEL, "messages": messages})["choices"][0]
            call = response["message"]["tool_calls"][0]
            arguments = json.loads(call["function"]["arguments"])
            observed.append((call["function"]["name"], arguments))
            content = {"ok": True, "data": json.dumps({"valid": True, "validationToken": "issued-" + str(index)})}
            messages.extend([response["message"], {"role": "tool", "tool_call_id": call["id"], "content": json.dumps(content)}])
        self.assertEqual(["edt_validate_request", "extension_manage"] * 2, [name for name, _ in observed])
        self.assertEqual("issued-0", observed[1][1]["validation_token"])
        self.assertEqual("issued-2", observed[3][1]["validation_token"])
        self.assertEqual("set_state", observed[2][1]["payload"]["command"])
        self.assertFalse({"project", "base_project", "extension_project"} & observed[1][1].keys())
        self.assertEqual("stop", completion({"model": MODEL, "messages": messages})["choices"][0]["finish_reason"])

    def test_native_adoption_stops_when_the_actual_tool_refuses(self):
        messages = [{"role": "user", "content": "ADOPT_NATIVE_FIXTURE|Catalog.Items"},
                    {"role": "tool", "tool_call_id": "adopt-validate", "content": json.dumps({"ok": False, "data": "refused"})}]
        with self.assertRaisesRegex(ValueError, "operation failed"):
            completion({"model": MODEL, "messages": messages})

    def test_recorded_accounting_preserves_the_synthetic_tool_response(self):
        response = completion({"model": MODEL, "messages": [{"role": "user", "content": "fixture"}]})
        original = json.loads(json.dumps(response))
        recorded = {"id": "gen-recorded", "model": "recorded-model", "usage": {"cost": 0.0001},
                    "finish_reason": response["choices"][0]["finish_reason"]}
        replayed = with_accounting(response, recorded)
        self.assertEqual(original, response)
        self.assertEqual(original["choices"], replayed["choices"])
        self.assertEqual("gen-recorded", replayed["id"])
        replayed["usage"]["cost"] = 99
        self.assertEqual(0.0001, recorded["usage"]["cost"])

    def test_recorded_finish_reason_must_match_the_synthetic_response(self):
        response = completion({"model": MODEL, "messages": [{"role": "user", "content": "fixture"}]})
        recorded = {"id": "gen-recorded", "model": "recorded-model", "usage": {}, "finish_reason": "stop"}
        with self.assertRaisesRegex(ValueError, "response stage"):
            with_accounting(response, recorded)

    def test_accounting_fixture_rejects_an_unversioned_or_incomplete_sequence(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "fixture.json"
            for value in [[], {}, {"schema_version": 1, "responses": []},
                          {"schema_version": 1, "responses": [{"id": "incomplete"}]}]:
                path.write_text(json.dumps(value), encoding="utf-8")
                with self.subTest(value=value), self.assertRaises(ValueError):
                    accounting_responses(path)

    def test_controlled_delivery_runs_tests_only_when_the_series_explicitly_requests_them(self):
        messages = [{"role": "user", "content": "DELIVER_NATIVE_FIXTURE|Extension|src/Module.bsl|Suite.One"},
                    {"role": "assistant", "tool_calls": [{"function": {"name": "edt_update_extension"}}]}]
        response = completion({"model": MODEL, "messages": messages})["choices"][0]
        call = response["message"]["tool_calls"][0]["function"]
        self.assertEqual("run_yaxunit_tests", call["name"])
        arguments = json.loads(call["arguments"])
        self.assertEqual(["Suite.One"], arguments["tests"])
        self.assertNotIn("expected_delivery", arguments)
        messages.append(response["message"])
        final = completion({"model": MODEL, "messages": messages})["choices"][0]
        self.assertEqual("stop", final["finish_reason"])
        self.assertIn("independent acceptance", final["message"]["content"])

    def test_controlled_delivery_uses_real_read_write_and_empty_target_arguments(self):
        messages = [{"role": "user", "content": "DELIVER_NATIVE_FIXTURE|Extension|src/Module.bsl"}]
        first = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        self.assertEqual("read_file", first["tool_calls"][0]["function"]["name"])
        messages.extend([first, {"role": "tool", "tool_call_id": "controlled-read",
                                "content": json.dumps({"ok": True, "data": "   1 | Function Example()\n   2 | EndFunction"})}])
        second = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        write = second["tool_calls"][0]["function"]
        self.assertEqual("write_file", write["name"])
        self.assertEqual("Function Example()\nEndFunction\n" + DELIVERY_MARKER + "\n",
                         json.loads(write["arguments"])["content"])
        messages.append(second)
        third = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        delivery = third["tool_calls"][0]["function"]
        self.assertEqual("edt_update_extension", delivery["name"])
        self.assertEqual({}, json.loads(delivery["arguments"]))
        messages.append(third)
        final = completion({"model": MODEL, "messages": messages})["choices"][0]
        self.assertEqual("stop", final["finish_reason"])
        self.assertIn("Assigned tests still require execution", final["message"]["content"])

    def test_controlled_delivery_refuses_missing_source_instead_of_inventing_it(self):
        messages = [{"role": "user", "content": "DELIVER_NATIVE_FIXTURE|Extension|src/Module.bsl"}]
        first = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        messages.extend([first, {"role": "tool", "tool_call_id": "controlled-read",
                                "content": json.dumps({"ok": False, "data": "missing"})}])
        with self.assertRaises(ValueError):
            completion({"model": MODEL, "messages": messages})

    def test_parent_fixture_reads_the_exact_declared_workspace_path_once(self):
        path = "ParentERP/src/Configuration/Configuration.mdo"
        messages = [{"role": "user", "content": "READ_PARENT_FIXTURE|" + path}]
        first = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        call = first["tool_calls"][0]
        self.assertEqual("read_file", call["function"]["name"])
        self.assertEqual({"path": path}, json.loads(call["function"]["arguments"]))
        messages.append(first)
        response = completion({"model": MODEL, "messages": messages})["choices"][0]
        self.assertEqual("stop", response["finish_reason"])
        self.assertIn("PARENT_CONTEXT_FIXTURE_FINISHED", response["message"]["content"])

    def test_verification_fixture_requires_real_write_and_scoped_diagnostics(self):
        messages = [{"role": "user", "content": "VERIFY_TOOLS_FIXTURE"}]
        first = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        calls = first["tool_calls"]
        self.assertEqual(9, len(calls))
        self.assertEqual("write_file", calls[0]["function"]["name"])
        self.assertEqual(EXPECTED_SOURCE, json.loads(calls[0]["function"]["arguments"])["content"])
        self.assertNotIn("scope", json.loads(calls[1]["function"]["arguments"]))
        by_id = {call["id"]: json.loads(call["function"]["arguments"]) for call in calls}
        self.assertNotIn("project_name", by_id["fixture-file"])
        self.assertEqual("../OtherProject/Module.bsl", by_id["fixture-outside-read"]["path"])
        messages.append(first)
        final = completion({"model": MODEL, "messages": messages})["choices"][0]
        self.assertEqual("stop", final["finish_reason"])
        self.assertIn("TOOLS_FIXTURE_FINISHED", final["message"]["content"])

    def test_architect_fixture_reads_then_questions_before_a_dependent_edit(self):
        messages = [{"role": "user", "content": "ASK_ARCHITECT_FIXTURE. Inspect the public interface."}]
        first = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        self.assertEqual("read_file", first["tool_calls"][0]["function"]["name"])
        messages.extend([first, {"role": "tool", "content": "public source"}])
        second = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        self.assertEqual(["ask_architect", "edit_file"], [call["function"]["name"] for call in second["tool_calls"]])
        question = json.loads(second["tool_calls"][0]["function"]["arguments"])
        self.assertEqual("architecture_conflict", question["reason"])

    def test_architect_continuation_finishes_after_receiving_the_reply(self):
        messages = [{"role": "user", "content": "ASK_ARCHITECT_FIXTURE\nRecorded architect reply\nKeep the public interface."}]
        response = completion({"model": MODEL, "messages": messages})["choices"][0]
        self.assertEqual("stop", response["finish_reason"])
        self.assertIn("ARCHITECT_FIXTURE_RESUMED", response["message"]["content"])
        self.assertNotIn("tool_calls", response["message"])

    def test_three_turn_fixture_requires_real_tool_roundtrips(self):
        messages = [{"role": "user", "content": "Fix the isolated fixture"}]
        first = completion({"model": MODEL, "messages": messages})
        first_message = first["choices"][0]["message"]
        self.assertEqual("read_file", first_message["tool_calls"][0]["function"]["name"])
        messages.extend([first_message, {"role": "tool", "content": "initial source"}])
        second_message = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        call = second_message["tool_calls"][0]["function"]
        self.assertEqual("write_file", call["name"])
        self.assertEqual({"path": FILE_PATH, "content": EXPECTED_SOURCE, "overwrite": True}, json.loads(call["arguments"]))
        messages.extend([second_message, {"role": "tool", "content": "written"}])
        final = completion({"model": MODEL, "messages": messages})
        self.assertEqual("stop", final["choices"][0]["finish_reason"])
        self.assertIn("Independent verification", final["choices"][0]["message"]["content"])
        self.assertNotIn("usage", final)

    def test_rejects_unexpected_model_and_streaming(self):
        with self.assertRaises(ValueError):
            completion({"model": "real-model"})
        with self.assertRaises(ValueError):
            completion({"model": MODEL, "stream": True})

    def test_preparation_is_a_separate_explicit_worker_job(self):
        from mock_provider import INITIAL_SOURCE
        messages = [{"role": "user", "content": "RESET_FIXTURE. Restore the initial module."}]
        first = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        messages.append(first)
        second = completion({"model": MODEL, "messages": messages})["choices"][0]["message"]
        arguments = json.loads(second["tool_calls"][0]["function"]["arguments"])
        self.assertEqual(INITIAL_SOURCE, arguments["content"])
        self.assertTrue(arguments["overwrite"])

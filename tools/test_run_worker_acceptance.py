"""Offline regression checks for the native acceptance criteria."""

import importlib.util
import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location("acceptance", Path(__file__).with_name("run-worker-acceptance.py"))
acceptance = importlib.util.module_from_spec(spec)
spec.loader.exec_module(acceptance)


class NativeMethodBatchTest(unittest.TestCase):
    def run_fixture(self, output, defect=None):
        driver = acceptance.load("tested_native_method_batch", Path(__file__).with_name("run-worker-native-context-acceptance.py"))
        source = output / "projects/WorkerAcceptanceTests/src/CommonModules/Тесты_Оснастка/Module.bsl"
        source.parent.mkdir(parents=True)
        source.write_bytes(b"unchanged native fixture")

        def body(name):
            return {"name": name, "startLine": 1, "endLine": 3, "text": "procedure " + name}

        def request(method, arguments):
            tool = arguments["name"]
            values = arguments["arguments"]
            if tool == "bsl_list_methods":
                data = {"items": [{"name": "First"}, {"name": "Second"}]}
            elif "name" in values and "names" in values:
                return {"result": {"isError": defect != "conflict_accepted"}}
            elif "names" in values:
                names = values["names"]
                data = {"methods": [{"name": names[0], "result": body(names[0])},
                                    {"name": names[1], "error": {"code": "METHOD_NOT_FOUND"}},
                                    {"name": names[2], "result": body(names[2])}]}
                if defect == "different_body":
                    data["methods"][0]["result"]["text"] = "stale body"
                if defect == "missing_code":
                    data["methods"][1]["error"]["code"] = "INTERNAL_ERROR"
                if defect == "name_order":
                    data["methods"].reverse()
            else:
                data = body(values["name"])
            return {"result": {"structuredContent": data}}

        return driver.verify_method_batch(None, request, None, output, {"verify_adoption": True})

    def test_native_method_batch_criterion_preserves_source_and_primary_results(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            result = self.run_fixture(output)
            self.assertEqual("passed", result["status"])
            self.assertTrue(result["source_preserved"])
            self.assertEqual(result, json.loads((output / "native-method-batch.json").read_text(encoding="utf-8")))

    def test_native_method_batch_criterion_rejects_mismatches(self):
        for defect in ["different_body", "missing_code", "name_order", "conflict_accepted"]:
            with self.subTest(defect=defect), tempfile.TemporaryDirectory() as directory:
                output = Path(directory)
                with self.assertRaises(RuntimeError):
                    self.run_fixture(output, defect)
                result = json.loads((output / "native-method-batch.json").read_text(encoding="utf-8"))
                self.assertEqual("failed", result["status"])
                self.assertTrue(result["source_preserved"])


class AcceptanceTest(unittest.TestCase):
    def test_default_versioned_assignment_matches_the_legacy_contract_exactly(self):
        with tempfile.TemporaryDirectory() as directory:
            project = Path(directory)
            (project / "worker-context.json").write_bytes(b"unchanged benchmark context\n")
            assignment = {"read_files": ["src/Module.bsl"], "bsp": "No BSP API"}
            expected = {**assignment, "schema_version": 2, "context_revision": "synthetic-context-1",
                        "read_files": ["src/Module.bsl", "worker-context.json"],
                        "context_sources": [{"id": "fixture-environment", "project": "task",
                                             "path": "worker-context.json", "version": "synthetic-fixture-1",
                                             "sha256": acceptance.sha(project / "worker-context.json")}],
                        "context_evidence": {category: {"status": "applicable", "source_ids": ["fixture-environment"]}
                                             for category in ("configuration", "platform", "rules")}}
            expected["context_evidence"]["bsp"] = {"status": "not_applicable", "source_ids": [], "reason": "No BSP API"}
            actual = acceptance.versioned_assignment(assignment, project)
            self.assertEqual(json.dumps(expected), json.dumps(actual))
            self.assertEqual(["src/Module.bsl"], assignment["read_files"])

    def test_versioned_assignment_can_bind_an_independent_document_context(self):
        with tempfile.TemporaryDirectory() as directory:
            project = Path(directory)
            baseline = project / "worker-context.json"
            baseline.write_bytes(b"Write only the benchmark module.\n")
            original = baseline.read_bytes()
            context = project / "native-output-context03.json"
            context.write_bytes(b"Create only Code.md and perform assigned native delivery.\n")
            assignment = {"read_files": [context.name, "src/Module.bsl"], "bsp": "No BSP API"}
            actual = acceptance.versioned_assignment(assignment, project, context_file=context.name,
                                                     context_revision="native-output-context-3",
                                                     context_version="native-document-fixture-3")
            self.assertEqual([context.name, "src/Module.bsl"], actual["read_files"])
            self.assertEqual("native-output-context-3", actual["context_revision"])
            source = actual["context_sources"][0]
            self.assertEqual(context.name, source["path"])
            self.assertEqual("native-document-fixture-3", source["version"])
            self.assertEqual(acceptance.sha(context), source["sha256"])
            self.assertNotEqual(acceptance.sha(baseline), source["sha256"])
            self.assertEqual(original, baseline.read_bytes())
            self.assertEqual([context.name, "src/Module.bsl"], assignment["read_files"])

    def test_versioned_assignment_keeps_one_existing_context_read_and_preserves_the_caller(self):
        with tempfile.TemporaryDirectory() as directory:
            project = Path(directory)
            (project / "worker-context.json").write_text("synthetic context", encoding="utf-8")
            for files in (["src/Module.bsl"], ["worker-context.json", "src/Module.bsl"]):
                with self.subTest(files=files):
                    assignment = {"read_files": list(files), "bsp": "No BSP dependency"}
                    result = acceptance.versioned_assignment(assignment, project)
                    self.assertEqual(files, assignment["read_files"])
                    self.assertEqual(1, result["read_files"].count("worker-context.json"))
                    self.assertEqual(2, result["schema_version"])
                    repeated = acceptance.versioned_assignment(result, project)
                    self.assertEqual(result, repeated)

    def test_codepilot_fixture_provider_is_staged_only_in_its_private_workspace(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "providers").mkdir()
            settings = root / "workspace/.metadata/.plugins/org.eclipse.core.runtime/.settings"
            settings.mkdir(parents=True)
            (settings / "platform.prefs").write_text("existing-runtime")
            acceptance.configure_fixture_provider(root, "http://127.0.0.1:1234/v1", "assigned-model", "codepilot")
            manifest = json.loads((root / "providers/providers.json").read_text(encoding="utf-8"))
            entry = manifest["providers"]["fixture"]
            self.assertEqual("codepilot", entry["provider_source"])
            self.assertNotIn("configuration_file", entry)
            prefs = root / "workspace/.metadata/.plugins/org.eclipse.core.runtime/.settings/com.codepilot1c.core.prefs"
            configuration = json.loads(prefs.read_text(encoding="ascii").split("llm.providers=", 1)[1])[0]
            self.assertEqual("unchanged-stored-default", configuration["model"])
            self.assertEqual("http://127.0.0.1:1234/v1", configuration["baseUrl"])
            self.assertEqual(["assigned-model"], entry["models"])
            self.assertEqual("existing-runtime", (settings / "platform.prefs").read_text())
            with self.assertRaises(RuntimeError):
                acceptance.configure_fixture_provider(root, "http://127.0.0.1:1234/v1", "assigned-model", "unknown")

    def test_accounting_verification_detects_missing_or_incorrect_totals(self):
        response = {"id": "gen-one", "model": "resolved", "finish_reason": "stop",
                    "usage": {"prompt_tokens": 7, "completion_tokens": 2, "total_tokens": 9, "cost": 0.00003}}
        metrics = {"model_requests": 1, "model_settled_calls": 1, "usage_status": "reported", "cost_status": "reported",
                   "usage_reported_requests": 1, "cost_reported_requests": 1, "durations_complete": True,
                   "usage": response["usage"], "cost": 0.00003,
                   "model_spans": [{"generation_id": "gen-one", "resolved_model": "resolved", "finish_reason": "stop",
                                    "request_index": 1, "usage_status": "reported", "cost_status": "reported",
                                    "usage": response["usage"], "status": "COMPLETED", "duration_complete": True, "cost": 0.00003}]}
        self.assertEqual("passed", acceptance.verify_replayed_accounting(metrics, [response])["status"])
        with self.assertRaisesRegex(RuntimeError, "replayed total cost"):
            acceptance.verify_replayed_accounting({**metrics, "cost": 0}, [response])
        with self.assertRaisesRegex(RuntimeError, "complete reported accounting"):
            acceptance.verify_replayed_accounting({**metrics, "usage_status": "partial"}, [response])
        with self.assertRaisesRegex(RuntimeError, "accounting request count"):
            acceptance.verify_replayed_accounting({**metrics, "model_settled_calls": 0}, [response])
        corrupted = json.loads(json.dumps(metrics))
        corrupted["model_spans"][0]["usage"]["total_tokens"] = 0
        with self.assertRaisesRegex(RuntimeError, "replayed request total_tokens"):
            acceptance.verify_replayed_accounting(corrupted, [response])

    def test_startup_refuses_unresolved_bundle_and_xtext_activation_timeout(self):
        host = "!ENTRY com.codepilot1c.core 1 0 2026-11-09 01:00:00\n!MESSAGE [McpHostHttpTransport] MCP host HTTP transport started on 127.0.0.1:8906\n"
        for entry in ["!ENTRY org.eclipse.tm.terminal.connector.local 4 0 2026-11-09 00:59:59\n!MESSAGE FrameworkEvent ERROR\n!STACK 0\norg.osgi.framework.BundleException: unresolved pty\n",
                      "!ENTRY org.eclipse.osgi 2 0 2026-11-09 00:59:59\n!MESSAGE activation timeout\n"]:
            with self.subTest(entry=entry), tempfile.TemporaryDirectory() as directory:
                log = Path(directory) / ".log"
                log.write_text("!SESSION fixture\n" + entry + host, encoding="utf-8")
                report = acceptance.startup_log_report(log)
                self.assertFalse(report["passed"])
                self.assertTrue(report["mcp_started"])
                self.assertEqual(1, len(report["unexpected_entries"]))

    def test_startup_gate_keeps_expected_runtime_refusals_outside_its_scope(self):
        with tempfile.TemporaryDirectory() as directory:
            log = Path(directory) / ".log"
            log.write_text("!SESSION fixture\n!ENTRY com.codepilot1c.core 1 0 2026-11-09 01:00:00\n"
                           "!MESSAGE [McpHostHttpTransport] MCP host HTTP transport started on 127.0.0.1:8906\n"
                           "!ENTRY com.codepilot1c.core 4 0 2026-11-09 01:00:01\n!MESSAGE expected negative tool test\n",
                           encoding="utf-8")
            self.assertTrue(acceptance.startup_log_report(log)["passed"])

    def test_startup_requires_a_valid_entry_and_actual_mcp_start_marker(self):
        for text in ["", "!SESSION fixture\n", "!ENTRY invalid\n!MESSAGE invalid\n"]:
            with self.subTest(text=text), tempfile.TemporaryDirectory() as directory:
                log = Path(directory) / ".log"
                log.write_text(text, encoding="utf-8")
                self.assertFalse(acceptance.startup_log_report(log)["passed"])

    def test_error_severity_on_start_marker_and_missing_session_are_rejected(self):
        marker = "!MESSAGE [McpHostHttpTransport] MCP host HTTP transport started on 127.0.0.1:8906\n"
        for text in ["!SESSION fixture\n!ENTRY com.codepilot1c.core 4 0 2026-11-09 01:00:00\n" + marker,
                     "!ENTRY com.codepilot1c.core 1 0 2026-11-09 01:00:00\n" + marker]:
            with self.subTest(text=text), tempfile.TemporaryDirectory() as directory:
                log = Path(directory) / ".log"
                log.write_text(text, encoding="utf-8")
                self.assertFalse(acceptance.startup_log_report(log)["passed"])

    def test_expected_tool_error_is_parsed_without_weakening_normal_calls(self):
        body = {"error_code": "INVALID_ARGUMENT", "message": "Assigned delivery is not current"}
        response = {"result": {"isError": True, "content": [{"type": "text", "text": "Error: " + json.dumps(body)}]}}
        with self.assertRaisesRegex(RuntimeError, "MCP tool request failed"):
            acceptance.unwrap(response)
        self.assertEqual(body, acceptance.unwrap(response, allow_error=True))
        response["result"]["content"][0]["text"] = "Error: not JSON"
        with self.assertRaises(RuntimeError):
            acceptance.unwrap(response, allow_error=True)

    def test_versioned_assignment_adds_explicit_source_evidence_without_mutating_input(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "worker-context.json").write_text("synthetic environment", encoding="utf-8")
            original = {"read_files": ["src/Module.bsl"], "bsp": "No BSP dependency"}
            prepared = acceptance.versioned_assignment(original, root)
            self.assertEqual(2, prepared["schema_version"])
            self.assertEqual(["src/Module.bsl"], original["read_files"])
            self.assertEqual("not_applicable", prepared["context_evidence"]["bsp"]["status"])
            self.assertEqual(acceptance.sha(root / "worker-context.json"), prepared["context_sources"][0]["sha256"])

    def test_private_registry_stages_only_the_exact_verified_product(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            archive = root / "package.zip"
            bundles = []
            version = "1.4.0.fixture"
            with zipfile.ZipFile(archive, "w") as package:
                for name in ["com.codepilot1c.core", "com.codepilot1c.ui"]:
                    content = name.encode()
                    path = "plugins/" + name + "_" + version + ".jar"
                    package.writestr(path, content)
                    bundles.append({"path": path, "sha256": hashlib.sha256(content).hexdigest()})
            gate = root / "gate.json"
            gate.write_text(json.dumps({"status": "passed", "version": version, "archive": str(archive),
                            "archive_sha256": acceptance.sha(archive), "bundles": bundles}), encoding="utf-8")
            registry = "\n".join(name + ",1.0.0,file:/original.jar,4,true"
                                  for name in ["com.codepilot1c.core", "com.codepilot1c.ui"])
            output = root / "private"
            output.mkdir()
            rewritten = acceptance.package_registry(registry, gate, output)
            self.assertNotIn("file:/original.jar", rewritten)
            self.assertIn(version, rewritten)
            self.assertTrue((output / "package-installation.json").is_file())
            self.assertEqual(2, len(list((output / "product-plugins").iterdir())))
            archive.write_bytes(b"changed archive")
            with self.assertRaises(ValueError):
                acceptance.package_registry(registry, gate, output)

    def test_private_registry_stages_pinned_target_dependencies(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            version = "1.4.0.fixture"
            dependency_name = "org.eclipse.tm.terminal.control"
            dependency_version = "5.6.0.fixture"
            archive = root / "package.zip"
            bundles = []
            dependency = None
            with zipfile.ZipFile(archive, "w") as package:
                for name, value in [("com.codepilot1c.core", version), ("com.codepilot1c.ui", version),
                                    (dependency_name, dependency_version)]:
                    content = name.encode()
                    path = "plugins/" + name + "_" + value + ".jar"
                    package.writestr(path, content)
                    item = {"path": path, "sha256": hashlib.sha256(content).hexdigest()}
                    if name == dependency_name:
                        dependency = {**item, "symbolic_name": name, "version": value}
                    else:
                        bundles.append(item)
            gate = root / "gate.json"
            gate.write_text(json.dumps({"status": "passed", "version": version, "archive": str(archive),
                            "archive_sha256": acceptance.sha(archive), "bundles": bundles,
                            "dependency_bundles": [dependency]}), encoding="utf-8")
            registry = "\n".join(name + ",1.0.0,file:/original.jar,4,true"
                                  for name in ["com.codepilot1c.core", "com.codepilot1c.ui"])
            output = root / "private"
            output.mkdir()
            rewritten = acceptance.package_registry(registry, gate, output)
            self.assertIn(dependency_name + "," + dependency_version + ",", rewritten)
            self.assertEqual(3, len(list((output / "product-plugins").iterdir())))
            installation = json.loads((output / "package-installation.json").read_text(encoding="utf-8"))
            self.assertEqual(dependency["sha256"], installation["bundles"][dependency_name]["sha256"])

    def test_initial_heap_is_bounded_and_replaces_the_previous_flag(self):
        original = ["java.exe", "-Xms80m", "-Xmx4096m", "-jar", "launcher.jar"]
        limited = acceptance.limit_edt_command(original,
                        {"heap_mb": 8192, "processors": 2, "initial_heap_mb": 4096})
        self.assertEqual(["-Xms4096m"], [value for value in limited if value.startswith("-Xms")])
        for initial in [None, True, 0, 8193, 128.5]:
            with self.subTest(initial=initial), self.assertRaises(ValueError):
                acceptance.limit_edt_command(original, {"heap_mb": 8192, "initial_heap_mb": initial})
        self.assertIn("-Xms80m", original)

    def test_resource_profiles_are_explicit_bounded_and_atomic(self):
        command = ["java.exe", "-Xmx8192m", "-XX:ActiveProcessorCount=16", "-jar", "launcher.jar"]
        original = command.copy()
        limited = acceptance.limit_edt_command(command, {"heap_mb": 4096, "processors": 4})
        self.assertEqual("-Xmx4096m", limited[1])
        self.assertEqual("-XX:ActiveProcessorCount=4", limited[2])
        for limits in [{"heap_mb": True}, {"processors": 2.5}, {"processors": 0},
                       {"heap_mb": 65536}, {"unknown": 1}, []]:
            with self.subTest(limits=limits), self.assertRaises(ValueError):
                acceptance.limit_edt_command(command, limits)
        self.assertEqual(original, command)

    def test_high_memory_profile_and_gc_logging_path(self):
        command = acceptance.limit_edt_command(["java.exe", "-jar", "launcher.jar"],
                                               {"heap_mb": 12288, "processors": 2})
        self.assertIn("-Xmx12288m", command)
        root = Path(__file__).parent.resolve()
        option = acceptance.gc_logging_argument(root / "fixture", root)
        self.assertEqual("-Xlog:gc*,safepoint:file=fixture/gc.log:time,uptime,level,tags", option)

    def test_private_edt_has_one_explicit_heap_and_processor_limit(self):
        command = ["java.exe", "-Xmx8192m", "-Xms80m", "-XX:ActiveProcessorCount=16", "-jar", "launcher.jar"]
        limited = acceptance.limit_edt_command(command)
        self.assertEqual(["-Xmx4096m"], [value for value in limited if value.startswith("-Xmx")])
        self.assertEqual(["-XX:ActiveProcessorCount=2"],
                         [value for value in limited if value.startswith("-XX:ActiveProcessorCount=")])
        self.assertEqual("java.exe", limited[0])
        self.assertIn("-Xms80m", limited)
        self.assertEqual(["-jar", "launcher.jar"], limited[-2:])
    def test_false_criterion_rejected_in_optimized_python(self):
        with self.assertRaisesRegex(RuntimeError, "sentinel"):
            acceptance.require(False, "sentinel")

    def test_read_requires_the_complete_exact_source(self):
        expected = "function\n    return value;\nend\n"
        result = {"ok": True, "data": "header\n   1 | function\r\n   2 |     return value;\r\n   3 | end\r\n"}
        acceptance.verify_read(result, expected)
        with self.assertRaisesRegex(RuntimeError, "complete source"):
            acceptance.verify_read(result, expected.replace("value", "different"))
        with self.assertRaisesRegex(RuntimeError, "read_file succeeded"):
            acceptance.verify_read({**result, "ok": False}, expected)

    def test_running_or_uncertain_provider_fails_cleanup(self):
        result = {"input_preserved": True, "workspace_shutdown_clean": True,
                  "provider_stop": {"running": False, "requires_attention": False}}
        self.assertTrue(acceptance.cleanup_complete(result))
        result["provider_stop"]["running"] = True
        self.assertFalse(acceptance.cleanup_complete(result))
        result["provider_stop"] = {"running": False, "requires_attention": True}
        self.assertFalse(acceptance.cleanup_complete(result))


if __name__ == "__main__":
    unittest.main()

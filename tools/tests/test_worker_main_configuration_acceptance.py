import copy
import importlib.util
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock


TOOLS = Path(__file__).resolve().parents[1]


def load(name, path):
    specification = importlib.util.spec_from_file_location(name, path)
    result = importlib.util.module_from_spec(specification)
    specification.loader.exec_module(result)
    return result


driver = load("tested_main_acceptance", TOOLS / "run-worker-main-configuration-acceptance.py")
provider = load("tested_main_provider", TOOLS / "worker-pilot/main_configuration_provider.py")


class CombinedWorkbenchReceiptTest(unittest.TestCase):
    def test_same_session_is_required_for_the_workbench_receipt(self):
        session = {"series_id": "private-1", "pid": 123, "package_version": "candidate", "archive_sha256": "a" * 64}
        with tempfile.TemporaryDirectory() as temporary:
            record = Path(temporary)
            session_file = record / "session.json"
            output = record / "workbench"
            output.mkdir()
            receipt = output / "result.json"
            data = {**session, "status": "passed", "passed_count": 12}
            driver.harness.write(receipt, data)
            with mock.patch.object(driver.subprocess, "run", return_value=mock.Mock(returncode=0)) as run:
                result = driver.verify_workbench(session_file, session, record)
                self.assertEqual(result, {"path": str(receipt), "sha256": driver.harness.sha(receipt), "passed": 12})
                self.assertIn(str(session_file), run.call_args.args[0])
                driver.harness.write(receipt, {**data, "pid": session["pid"] + 1})
                with self.assertRaisesRegex(RuntimeError, "same running EDT"):
                    driver.verify_workbench(session_file, session, record)


class SharedMockProviderLogTest(unittest.TestCase):
    def handler(self, log, capture_requests):
        server = mock.Mock()
        with mock.patch.object(provider.shared, "ThreadingHTTPServer", return_value=server) as constructor:
            provider.shared.serve(0, log, capture_requests=capture_requests)
        server.server_close.assert_called_once_with()
        return object.__new__(constructor.call_args.args[1])

    def test_fifth_rejected_request_is_logged_before_generic_400_with_opt_in_payloads(self):
        for capture in [False, True]:
            with self.subTest(capture=capture), tempfile.TemporaryDirectory() as temporary:
                log = Path(temporary) / "provider.jsonl"
                handler = self.handler(log, capture)
                payload = {"model": provider.MODEL, "messages": [{"role": "user", "content": "private-body-marker"}]}
                body = json.dumps(payload).encode("utf-8")
                response = {"choices": [{"finish_reason": "stop"}]}

                def reply(status, value):
                    if status == 400:
                        self.assertEqual({"error": "Invalid fixture request"}, value)
                        self.assertEqual(5, len(log.read_text(encoding="utf-8").splitlines()))

                handler.path = "/v1/chat/completions"
                handler.reply = mock.Mock(side_effect=reply)
                handler.headers = {"Content-Length": str(len(body)), "Authorization": "Bearer private-header-marker"}
                outcomes = [response] * 4 + [ValueError("Actual tool response failed: main-delivery")]
                with mock.patch.object(provider.shared, "completion", side_effect=outcomes), \
                        mock.patch.object(provider.shared.time, "perf_counter_ns", side_effect=range(0, 100_000_000, 1_000_000)):
                    for _ in outcomes:
                        handler.rfile = io.BytesIO(body)
                        handler.do_POST()
                events = [json.loads(line) for line in log.read_text(encoding="utf-8").splitlines()]
                self.assertEqual(4, sum(event["kind"] == "synthetic_model_request" for event in events))
                rejected = events[-1]
                self.assertEqual("synthetic_model_request_rejected", rejected["kind"])
                self.assertEqual(400, rejected["http_status"])
                self.assertEqual("ValueError", rejected["error_type"])
                self.assertEqual("Actual tool response failed: main-delivery", rejected["reason"])
                self.assertEqual([1.0] * 4, [event["duration_ms"] for event in events[:-1]])
                self.assertEqual(2.0, rejected["duration_ms"])
                self.assertEqual("request processing before rejection response", rejected["duration_scope"])
                self.assertEqual(capture, "request" in rejected)
                if capture:
                    self.assertEqual(payload, rejected["request"])
                else:
                    self.assertNotIn("private-body-marker", json.dumps(events))
                self.assertNotIn("private-header-marker", json.dumps(events))
                self.assertEqual(mock.call(400, {"error": "Invalid fixture request"}), handler.reply.call_args)

    def test_invalid_json_length_and_truncated_body_are_recorded_without_header_or_implicit_payload_capture(self):
        malformed = b'{"private":"private-body-marker"'
        cases = [({}, b"", "ValueError"),
                 ({"Content-Length": "private-header-marker"}, b"{}", "ValueError"),
                 ({"Content-Length": "0"}, b"", "ValueError"),
                 ({"Content-Length": "-1"}, b"", "ValueError"),
                 ({"Content-Length": str(2 * 1024 * 1024 + 1)}, b"", "ValueError"),
                 ({"Content-Length": "3"}, b"{}", "ValueError"),
                 ({"Content-Length": str(len(malformed))}, malformed, "JSONDecodeError"),
                 ({"Content-Length": "1"}, b"\xff", "UnicodeDecodeError"),
                 ({"Content-Length": "2"}, b"[]", "ValueError")]
        for capture in [False, True]:
            for headers, body, error_type in cases:
                with self.subTest(capture=capture, headers=headers, error_type=error_type), tempfile.TemporaryDirectory() as temporary:
                    log = Path(temporary) / "provider.jsonl"
                    handler = self.handler(log, capture)
                    handler.path = "/v1/chat/completions"
                    handler.headers = {**headers, "Authorization": "Bearer private-header-marker"}
                    handler.rfile = io.BytesIO(body)
                    handler.reply = mock.Mock()
                    with mock.patch.object(provider.shared, "completion") as completion:
                        handler.do_POST()
                    completion.assert_not_called()
                    handler.reply.assert_called_once_with(400, {"error": "Invalid fixture request"})
                    events = log.read_text(encoding="utf-8").splitlines()
                    self.assertEqual(1, len(events))
                    rejected = json.loads(events[0])
                    self.assertEqual(error_type, rejected["error_type"])
                    self.assertNotIn("private-header-marker", events[0])
                    if not capture:
                        self.assertFalse({"request", "request_body", "response"}.intersection(rejected))
                        self.assertNotIn("private-body-marker", events[0])
                    elif body == malformed:
                        self.assertEqual(malformed.decode("utf-8"), rejected["request_body"])


class MainProviderTest(unittest.TestCase):
    def payload(self, *, parts=False):
        task = provider.PREFIX + "CpUpgradeForms|" + driver.POSITIVE
        return {"model": provider.MODEL, "messages": [{"role": "user", "content":
                 [{"type": "text", "text": task}] if parts else task}]}

    def tool(self, payload, identifier, data, *, ok=True, parts=False):
        text = json.dumps({"ok": ok, "data": data}, ensure_ascii=False)
        payload["messages"].append({"role": "tool", "tool_call_id": identifier,
                                    "content": [{"type": "text", "text": text}] if parts else text})

    def call(self, payload):
        message = provider.completion(payload)["choices"][0]["message"]
        call = message["tool_calls"][0]
        return call["id"], call["function"]["name"], json.loads(call["function"]["arguments"])

    def numbered(self, source):
        return "\n".join(str(index) + " | " + line for index, line in enumerate(source.splitlines(), 1))

    def test_string_and_text_parts_both_start_with_the_actual_main_source_read(self):
        for parts in [False, True]:
            with self.subTest(parts=parts):
                self.assertEqual(("main-read", "read_file", {"path": "CpUpgradeForms/" + driver.MAIN_MODULE}), self.call(self.payload(parts=parts)))

    def test_behavioral_edit_is_derived_from_the_actual_numbered_source_and_preserves_other_lines(self):
        payload = self.payload(parts=True)
        source = (driver.FIXTURE / "NativeMainOracle/Module.bsl").read_text(encoding="utf-8")
        self.tool(payload, "main-read", self.numbered(source), parts=True)
        identifier, name, arguments = self.call(payload)
        self.assertEqual(("main-write", "write_file"), (identifier, name))
        self.assertEqual(source.replace("Левое - Правое", "Левое + Правое"), arguments["content"])
        self.assertTrue(arguments["overwrite"])

    def test_write_is_followed_by_an_actual_readback(self):
        payload = self.payload()
        self.tool(payload, "main-write", "saved")
        self.assertEqual("main-readback", self.call(payload)[0])
        self.assertEqual("read_file", self.call(payload)[1])

    def test_verified_readback_exposes_only_empty_canonical_main_delivery_arguments(self):
        payload = self.payload()
        self.tool(payload, "main-readback", "1 | Возврат Левое + Правое;")
        self.assertEqual(("main-delivery", "edt_diagnostics", {}), self.call(payload))

    def test_stale_readback_never_calls_delivery(self):
        payload = self.payload()
        self.tool(payload, "main-readback", "1 | Возврат Левое - Правое;")
        with self.assertRaises(ValueError):
            self.call(payload)

    def test_delivery_runs_exact_oracle_on_assigned_main_project(self):
        payload = self.payload()
        self.tool(payload, "main-delivery", {"updated": True})
        identifier, name, arguments = self.call(payload)
        self.assertEqual(("main-test", "run_yaxunit_tests"), (identifier, name))
        self.assertEqual("CpUpgradeForms", arguments["project_name"])
        self.assertEqual([driver.POSITIVE], arguments["tests"])
        self.assertNotIn("update_database", arguments)
        self.assertNotIn("expected_delivery", arguments)

    def test_delivery_waits_at_the_independent_gate_before_emitting_the_test_call(self):
        payload = self.payload()
        self.tool(payload, "main-delivery", {"updated": True})
        with mock.patch.object(provider, "delivery_gate") as gate:
            self.assertEqual("run_yaxunit_tests", self.call(payload)[1])
            gate.assert_called_once_with(payload)

    def test_gate_release_is_linked_to_the_exact_pending_request_and_independent_checkpoint(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            receipts = root / "mock-requests"
            checkpoint = root / "main-acceptance/pre-test-checkpoint.json"
            checkpoint.parent.mkdir()
            checkpoint.write_text('{"independent":true}')
            def release(_):
                gate = receipts / "main-delivery"
                provider.atomic_write(gate / "release.json", {"ready_sha256": driver.harness.sha(gate / "ready.json"),
                                      "checkpoint_sha256": driver.harness.sha(checkpoint)})
            with mock.patch.object(provider, "GATE_ROOT", receipts), mock.patch.object(provider.time, "sleep", side_effect=release):
                provider.delivery_gate(self.payload(parts=True))
            state = driver.read(receipts / "main-delivery/state.json")
            self.assertEqual("released", state["phase"])
            self.assertEqual(driver.harness.sha(receipts / "main-delivery/request.json"), state["request_sha256"])
            self.assertGreaterEqual(state["finished_unix_s"], state["started_unix_s"])

    def test_gate_cancel_and_deadline_are_failures_with_no_test_release(self):
        for cancelled in [False, True]:
            with self.subTest(cancelled=cancelled), tempfile.TemporaryDirectory() as temporary:
                receipts = Path(temporary) / "mock-requests"
                def cancel(_):
                    provider.atomic_write(receipts / "main-delivery/cancel.json", {"cancelled": True})
                with mock.patch.object(provider, "GATE_ROOT", receipts):
                    if cancelled:
                        with mock.patch.object(provider.time, "sleep", side_effect=cancel), self.assertRaises(ValueError):
                            provider.delivery_gate(self.payload())
                    else:
                        with mock.patch.object(provider.time, "monotonic", side_effect=[0, 0, 0, 91, 91]), self.assertRaises(TimeoutError):
                            provider.delivery_gate(self.payload())
                self.assertEqual("failed", driver.read(receipts / "main-delivery/state.json")["phase"])
                self.assertFalse((receipts / "main-delivery/release.json").exists())

    def test_atomic_writer_retries_only_permission_errors_with_a_bounded_deadline(self):
        with tempfile.TemporaryDirectory() as temporary:
            path = Path(temporary) / "result.json"
            replace = provider.os.replace
            attempts = []
            def transient(source, target):
                attempts.append(target)
                if len(attempts) < 3:
                    raise PermissionError("concurrent reader")
                replace(source, target)
            with mock.patch.object(provider.os, "replace", side_effect=transient), mock.patch.object(provider.time, "sleep"):
                provider.atomic_write(path, {"complete": True})
            self.assertEqual(3, len(attempts))
            self.assertEqual({"complete": True}, driver.read(path))
            with mock.patch.object(provider.os, "replace", side_effect=PermissionError("held")), \
                    mock.patch.object(provider.time, "monotonic", side_effect=[0, 1]), self.assertRaises(PermissionError):
                provider.atomic_write(path, {})
            with mock.patch.object(provider.os, "replace", side_effect=OSError("other failure")) as operation, self.assertRaises(OSError):
                provider.atomic_write(path, {})
            self.assertEqual(1, operation.call_count)

    def test_failed_actual_tool_response_is_rejected(self):
        payload = self.payload()
        self.tool(payload, "main-delivery", "failed", ok=False)
        with self.assertRaises(ValueError):
            self.call(payload)

    def test_unnumbered_or_ambiguous_initial_source_cannot_be_written(self):
        for source in ["Возврат Левое - Правое;", "1 | Возврат Левое - Правое;\n2 | Возврат Левое - Правое;"]:
            with self.subTest(source=source):
                payload = self.payload()
                self.tool(payload, "main-read", source)
                with self.assertRaises(ValueError):
                    self.call(payload)

    def test_unknown_or_foreign_task_has_no_legacy_fallback_write(self):
        for task in ["do anything", "DELIVER_NATIVE_FIXTURE|WorkerAcceptanceTests|Module.bsl",
                     provider.PREFIX + "OtherProject|" + driver.POSITIVE,
                     "RUN_YAX_FIXTURE|WorkerAcceptanceTests|" + driver.POSITIVE]:
            payload = self.payload()
            payload["messages"][0]["content"] = task
            with self.subTest(task=task), self.assertRaises(ValueError):
                self.call(payload)

    def test_exact_test_only_case_accepts_text_parts_without_modifying_shared_readback_semantics(self):
        payload = self.payload()
        payload["messages"][0]["content"] = [{"type": "text", "text": "RUN_YAX_FIXTURE|CpUpgradeForms|" + driver.CANCEL}]
        original = copy.deepcopy(payload)
        _, name, arguments = self.call(payload)
        self.assertEqual("run_yaxunit_tests", name)
        self.assertEqual([driver.CANCEL], arguments["tests"])
        self.assertEqual(original, payload)


class MainDriverTest(unittest.TestCase):
    def test_source_manifest_timer_keeps_the_independent_reader_and_exact_manifest(self):
        with tempfile.TemporaryDirectory() as temporary:
            project = Path(temporary)
            (project / ".project").write_bytes(b"owned source")
            metrics = {}
            with mock.patch.object(driver.time, "perf_counter_ns", side_effect=[1_000_000, 6_000_000]):
                actual = driver.source_manifest(project, metrics=metrics)
            self.assertEqual({".project": driver.harness.sha(project / ".project")}, actual)
            self.assertEqual({"wall_ms": 5.0, "files": 1,
                "reader": "independent_python_full_manifest"}, metrics)

    def test_public_observation_uses_single_checkpoint_only_when_explicitly_selected(self):
        client = object.__new__(driver.Client)
        client.call = mock.Mock(return_value={"configuration_synchronized": True, "source_snapshot_stable": True,
            "generation_available": True, "source_receipt": {"complete": True}})
        client.observe("Main")
        client.call.assert_called_once_with("edt_infobase_state",
            {"project": "Main", "delivery_identity": True, "source_receipt": True})
        client.call.reset_mock()
        client.observe("Main", source_observation_strategy="native_bracketed_single_content_capture")
        client.call.assert_called_once_with("edt_infobase_state", {"project": "Main", "delivery_identity": True,
            "source_receipt": True, "source_observation_strategy": "native_bracketed_single_content_capture"})
        client.call.reset_mock()
        with self.assertRaises(RuntimeError):
            client.observe("Main", source_observation_strategy="unknown")
        client.call.assert_not_called()

    def test_added_module_keeps_native_collection_order_and_existing_references(self):
        for references in [
                "  <roles>Role.Admin</roles>\n  <documents>Document.FormFixture</documents>\n",
                "  <roles>Role.Admin</roles>\n  <commonModules>CommonModule.Existing</commonModules>\n"
                "  <documents>Document.FormFixture</documents>\n"]:
            with self.subTest(references=references), tempfile.TemporaryDirectory() as temporary:
                project = Path(temporary)
                configuration = project / "src/Configuration/Configuration.mdo"
                configuration.parent.mkdir(parents=True)
                configuration.write_text(
                    '<mdclass:Configuration xmlns:mdclass="http://g5.1c.ru/v8/dt/metadata/mdclass">\n'
                    + references + '</mdclass:Configuration>\n', encoding="utf-8")
                driver.add_module(project, "NativeMainOracle", "ff3ee9d5-09f8-4c91-b880-cb1f877fe59b")
                content = configuration.read_text(encoding="utf-8")
                reference = "<commonModules>CommonModule.NativeMainOracle</commonModules>"
                self.assertEqual(1, content.count(reference))
                self.assertLess(content.index("</roles>"), content.index(reference))
                self.assertLess(content.index(reference), content.index("<documents>"))
                if "CommonModule.Existing" in references:
                    self.assertLess(content.index("CommonModule.Existing"), content.index(reference))
                self.assertEqual("Document.FormFixture", driver.ET.parse(configuration).getroot().findtext("documents"))

    def approved_seed(self, root):
        project = root / "approved-projects" / driver.MAIN
        (project / "src/Configuration").mkdir(parents=True)
        (project / ".project").write_text("<projectDescription><name>" + driver.MAIN + "</name></projectDescription>")
        (project / "src/Configuration/Configuration.mdo").write_text(
            '<mdclass:Configuration xmlns:mdclass="http://g5.1c.ru/v8/dt/metadata/mdclass"></mdclass:Configuration>')
        receipt = root / "approved-seed.json"
        driver.harness.write(receipt, {"schema_version": 1, "status": "approved_for_isolated_bootstrap",
                                      "project_name": driver.MAIN, "project": str(project),
                                      "sources": driver.source_manifest(project)})
        return {"main_seed_receipt": str(receipt), "main_seed_receipt_sha256": driver.harness.sha(receipt)}

    def fixture(self, root):
        for name in [driver.MAIN, driver.ORACLE]:
            project = root / "native/projects" / name
            (project / "src/Configuration").mkdir(parents=True)
            (project / "src/Configuration/Configuration.mdo").write_text(
                '<mdclass:Configuration xmlns:mdclass="http://g5.1c.ru/v8/dt/metadata/mdclass"></mdclass:Configuration>', encoding="utf-8")
            (project / ".project").write_text(name, encoding="utf-8")
        return driver.install_fixture(root)

    def report(self, root, test, *, failed=False, cancelled=False, project=None):
        run = root / "workspace/.codepilot/runs/yaxunit/current"
        run.mkdir(parents=True)
        junit = run / "junit.xml"
        module, method = test.split(".", 1)
        junit.write_text('<testsuite><testcase classname="' + module + '.Набор" name="' + method
                         + '" context="Сервер">' + ('<failure message="intentional"/>' if failed else '') + '</testcase></testsuite>', encoding="utf-8")
        body = {"project_name": project or driver.MAIN, "runtime_project_name": driver.MAIN,
                "tests_total": 1, "tests_failed": 1 if failed else 0, "tests_verified": not failed,
                "status": "failed" if failed else "passed", "junit_xml_path": str(junit)}
        if cancelled:
            body.update(error_code="PROCESS_CANCELLED", tests_total=0, tests_verified=False)
            junit.unlink()
        result = run / "result.json"
        driver.harness.write(result, body)
        return result

    def state(self, generation="old", source="a" * 64):
        return {"target_binding": "b" * 64, "generation_id": generation, "source_receipt": {"sha256": source}}

    def test_new_fixture_adds_separate_main_and_oracle_without_overwriting_existing_sources(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            manifest = self.fixture(root)
            main = root / "native/projects" / driver.MAIN
            oracle = root / "native/projects" / driver.ORACLE
            self.assertFalse(manifest["worker_admitted"])
            self.assertEqual(driver.MAIN, (main / ".project").read_text())
            self.assertIn("Левое - Правое", (main / driver.MAIN_MODULE).read_text(encoding="utf-8"))
            oracle_source = (oracle / driver.ORACLE_MODULE).read_text(encoding="utf-8")
            self.assertIn("NativeMainOracle.Сумма(3, 4)", oracle_source)
            self.assertIn(".Равно(7)", oracle_source)
            self.assertIn(".Равно(8)", oracle_source)
            self.assertEqual(3, oracle_source.count("ДобавитьСерверныйТест"))
            self.assertIn("120000", oracle_source)
            self.assertEqual(manifest["sources"][driver.ORACLE], driver.source_manifest(oracle))

    def test_prepare_aligns_jvm_and_windows_home_with_fixed_private_base_before_launch(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            output = root / "private-run"
            plan = root / "stand/launch-plan.json"
            plan.parent.mkdir()
            plan.write_text("{}")
            profile = root / "profile.json"
            seed_profile = self.approved_seed(root)
            driver.harness.write(profile, {"output": str(output), "plan": str(plan), "package_gate": "fixture-gate.json",
                                            "probe_jar": "fixture-probe.jar", **seed_profile})

            def launcher_prepare(*args, **kwargs):
                self.assertTrue(kwargs["headless"])
                output.mkdir()
                driver.harness.write(output / "effective-plan.json", {
                    "command": ["java", "-Duser.home=previous-home", "-Dosgi.user.area=previous-user-area"],
                    "environment_overrides": {key: "previous-home" for key in
                                              ["HOME", "USERPROFILE", "HOMEDRIVE", "HOMEPATH", "APPDATA", "LOCALAPPDATA"]}})
                return {"output": str(output), "status": "prepared"}

            def native_prepare(stand, destination, *, main_project_source=None):
                self.assertEqual(plan.parent, stand)
                self.assertEqual(output / "native", destination)
                self.assertEqual(root / "approved-projects" / driver.MAIN, main_project_source)
                (destination / "home/test-bases/yax/base").mkdir(parents=True)
                metadata = destination / "workspace/.metadata"
                metadata.mkdir(parents=True)
                (metadata / "runtime-prefs-marker").write_text("private-native-prefs")
                for name in [driver.MAIN, driver.ORACLE]:
                    project = destination / "projects" / name
                    if name == driver.MAIN:
                        driver.shutil.copytree(main_project_source, project)
                        continue
                    (project / "src/Configuration").mkdir(parents=True)
                    (project / ".project").write_text(name)
                    (project / "src/Configuration/Configuration.mdo").write_text(
                        '<mdclass:Configuration xmlns:mdclass="http://g5.1c.ru/v8/dt/metadata/mdclass"></mdclass:Configuration>')

            original_add_module = driver.add_module

            def add_module(project, name, identity):
                if name == "NativeMainOracle":
                    frozen = driver.read(output / "main-configuration-fixture.json")
                    self.assertEqual("approved_main_seed_copied", frozen["stage"])
                    seed = frozen["main_seed"]
                    self.assertEqual(seed_profile["main_seed_receipt_sha256"], seed["receipt_sha256"])
                    self.assertEqual(seed["approved_receipt"]["sources"], seed["copied_sources"])
                    self.assertFalse((project / driver.MAIN_MODULE).exists())
                original_add_module(project, name, identity)

            with mock.patch.object(driver.launcher, "prepare", side_effect=launcher_prepare), \
                    mock.patch.object(driver.native, "prepare", side_effect=native_prepare), \
                    mock.patch.object(driver, "add_module", side_effect=add_module), \
                    mock.patch.object(driver.launcher, "launch") as launch:
                driver.prepare(profile)
                launch.assert_not_called()
            effective = driver.read(output / "effective-plan.json")
            home = output / "native/home"
            self.assertEqual(["-Duser.home=" + str(home)], [item for item in effective["command"] if item.startswith("-Duser.home=")])
            self.assertEqual(["-Dosgi.user.area=" + (home / "user").as_uri()],
                             [item for item in effective["command"] if item.startswith("-Dosgi.user.area=")])
            environment = effective["environment_overrides"]
            self.assertEqual(str(home), environment["HOME"])
            self.assertEqual(str(home), environment["USERPROFILE"])
            self.assertEqual(home.drive, environment["HOMEDRIVE"])
            self.assertEqual(str(home)[len(home.drive):], environment["HOMEPATH"])
            self.assertEqual(str(home / "AppData/Roaming"), environment["APPDATA"])
            self.assertEqual(str(home / "AppData/Local"), environment["LOCALAPPDATA"])
            base = Path(driver.read(output / "main-configuration-fixture.json")["base"]).resolve()
            self.assertEqual((home / "test-bases/yax/base").resolve(), base)
            self.assertTrue(base.is_relative_to(home.resolve()))
            self.assertFalse(base.is_relative_to((output / "workspace").resolve()))
            frozen = driver.read(output / "main-configuration-fixture.json")
            self.assertEqual(seed_profile["main_seed_receipt_sha256"], frozen["main_seed"]["receipt_sha256"])

    def test_seed_rejections_happen_before_any_output_creation(self):
        for change in ["missing", "missing_file", "receipt_bytes", "source_bytes", "new_source", "schema", "status", "project_name", "actual_name"]:
            with self.subTest(change=change), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                seed_profile = self.approved_seed(root)
                receipt_path = Path(seed_profile["main_seed_receipt"])
                receipt = driver.read(receipt_path)
                project = Path(receipt["project"])
                if change == "missing":
                    seed_profile = {}
                elif change == "missing_file":
                    receipt_path.unlink()
                elif change == "receipt_bytes":
                    receipt_path.write_text(receipt_path.read_text() + "\n")
                elif change == "source_bytes":
                    (project / "src/Configuration/Configuration.mdo").write_text("changed")
                elif change == "new_source":
                    (project / "src/new-source.bsl").write_text("changed")
                else:
                    if change == "schema":
                        receipt["schema_version"] = True
                    elif change == "status":
                        receipt["status"] = "pending"
                    elif change == "project_name":
                        receipt["project_name"] = "Other"
                    elif change == "actual_name":
                        (project / ".project").write_text("<projectDescription><name>Other</name></projectDescription>")
                        receipt["sources"] = driver.source_manifest(project)
                    driver.harness.write(receipt_path, receipt)
                    seed_profile["main_seed_receipt_sha256"] = driver.harness.sha(receipt_path)
                output = root / "private-run"
                profile = root / "profile.json"
                driver.harness.write(profile, {"output": str(output), **seed_profile})
                with mock.patch.object(driver.launcher, "prepare") as launch_prepare:
                    with self.assertRaises((RuntimeError, FileNotFoundError)):
                        driver.prepare(profile)
                    launch_prepare.assert_not_called()
                self.assertFalse(output.exists())

    def test_changed_copy_is_rejected_before_oracle_generation_and_freeze(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            seed_profile = self.approved_seed(root)
            output = root / "private-run"
            profile = root / "profile.json"
            driver.harness.write(profile, {"output": str(output), "plan": str(root / "plan.json"),
                                          "package_gate": "fixture-gate.json", "probe_jar": "fixture-probe.jar", **seed_profile})
            def launcher_prepare(*args, **kwargs):
                output.mkdir()
                return {"status": "prepared"}
            def native_prepare(stand, destination, *, main_project_source=None):
                copied = destination / "projects" / driver.MAIN
                driver.shutil.copytree(main_project_source, copied)
                (copied / "src/Configuration/Configuration.mdo").write_text("changed during copy")
            with mock.patch.object(driver.launcher, "prepare", side_effect=launcher_prepare), \
                    mock.patch.object(driver.native, "prepare", side_effect=native_prepare), \
                    mock.patch.object(driver, "install_fixture") as install:
                with self.assertRaisesRegex(RuntimeError, "copied main seed differs"):
                    driver.prepare(profile)
                install.assert_not_called()
            self.assertFalse((output / "main-configuration-fixture.json").exists())

    def test_seed_receipt_project_ancestors_and_nested_links_are_rejected_before_output_creation(self):
        for kind, method in [("receipt", "is_symlink"), ("project", "is_symlink"), ("ancestor", "is_junction"),
                             ("module", "is_symlink"), ("extra", "is_junction")]:
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                seed_profile = self.approved_seed(root)
                project = root / "approved-projects" / driver.MAIN
                targets = {"receipt": Path(seed_profile["main_seed_receipt"]), "project": project,
                           "ancestor": project.parent, "module": project / "src/Configuration/Configuration.mdo",
                           "extra": project / "extra"}
                if kind == "extra":
                    targets[kind].mkdir()
                original = getattr(Path, method)
                def linked(path):
                    return path == targets[kind] or original(path)
                output = root / "private-run"
                profile = root / "profile.json"
                driver.harness.write(profile, {"output": str(output), **seed_profile})
                with mock.patch.object(Path, method, linked), mock.patch.object(driver.launcher, "prepare") as launch_prepare:
                    with self.assertRaises(RuntimeError):
                        driver.prepare(profile)
                    launch_prepare.assert_not_called()
                self.assertFalse(output.exists())

    def test_native_preparer_preserves_two_argument_callers_and_overrides_only_main_source(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            stand = root / "stand"
            for name in [driver.MAIN, driver.ORACLE]:
                project = stand / "projects" / name
                project.mkdir(parents=True)
                (project / ".project").write_text("original " + name)
            base = stand / "home/test-bases/yax/base"
            base.mkdir(parents=True)
            (base / "1Cv8.1CD").write_bytes(b"tiny private fixture")
            plugins = stand / "workspace/.metadata/.plugins"
            prefs = plugins / "org.eclipse.core.runtime/.settings"
            prefs.mkdir(parents=True)
            (prefs / "com._1c.g5.v8.dt.platform.services.core.prefs").write_text("PREF_RUNTIME_INSTALLATIONS_XML_fixture=2342\n")
            launches = plugins / "org.eclipse.debug.core/.launches"
            launches.mkdir(parents=True)
            for name in [driver.MAIN, driver.ORACLE]:
                (launches / ("WorkerAcceptance-" + name + ".launch")).write_text("fixture")
            seed = root / "clean-seed"
            seed.mkdir()
            (seed / ".project").write_text("approved main")
            for selected in [None, seed]:
                output = root / ("legacy-copy" if selected is None else "seed-copy")
                if selected is None:
                    driver.native.prepare(stand, output)
                else:
                    driver.native.prepare(stand, output, main_project_source=selected)
                expected = "original " + driver.MAIN if selected is None else "approved main"
                self.assertEqual(expected, (output / "projects" / driver.MAIN / ".project").read_text())
                self.assertEqual("original " + driver.ORACLE, (output / "projects" / driver.ORACLE / ".project").read_text())
                self.assertEqual(b"tiny private fixture", (output / "home/test-bases/yax/base/1Cv8.1CD").read_bytes())

    def test_main_assignment_pins_four_field_policy_and_grants_only_one_main_write(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            self.fixture(root)
            project = root / "native/projects" / driver.MAIN
            specification = driver.specification(project, driver.POSITIVE, delivery=self.state())
            assignment = specification["assignment"]
            self.assertEqual([driver.MAIN_MODULE], assignment["write_files"])
            self.assertEqual({"mode", "target_binding", "initial_source_sha256", "initial_generation_id"}, set(assignment["delivery"]))
            self.assertEqual("native_configuration", assignment["delivery"]["mode"])
            self.assertNotIn("parent_project", assignment)
            self.assertNotIn("edt_update_extension", specification["allowed_tools"])
            self.assertEqual(2, assignment["schema_version"])

    def test_test_only_assignment_pins_existing_main_delivery_and_has_no_writes(self):
        with tempfile.TemporaryDirectory() as temporary:
            project = Path(temporary)
            (project / "worker-context.json").write_text("{}")
            expected = {"target_binding": "b" * 64, "source_sha256": "c" * 64, "generation_id": "new"}
            specification = driver.specification(project, driver.CANCEL, expected=expected)
            self.assertEqual([], specification["assignment"]["write_files"])
            self.assertEqual(expected, specification["assignment"]["expected_delivery"])
            self.assertNotIn("delivery", specification["assignment"])
        self.assertEqual(["read_file", "run_yaxunit_tests", "ask_architect"], specification["allowed_tools"])

    def test_oracle_generation_source_and_binding_are_all_immutable(self):
        before = self.state()
        driver.unchanged_oracle(before, copy.deepcopy(before))
        for key in ["generation_id", "target_binding", "source_receipt"]:
            after = copy.deepcopy(before)
            after[key] = {"sha256": "changed"} if key == "source_receipt" else "changed"
            with self.subTest(key=key), self.assertRaises(RuntimeError):
                driver.unchanged_oracle(before, after)

    def test_positive_primary_report_requires_real_exact_junit(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = self.report(root, driver.POSITIVE)
            evidence = driver.primary_report(path, root, driver.POSITIVE, "positive")
            self.assertEqual(driver.harness.sha(Path(evidence["junit_file"])), evidence["junit_sha256"])

    def test_intentional_failure_and_baseline_red_require_failed_primary_junit(self):
        for kind in ["expected_failure", "baseline_red"]:
            with self.subTest(kind=kind), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                path = self.report(root, driver.POSITIVE, failed=True)
                driver.primary_report(path, root, driver.POSITIVE, kind)
                with self.assertRaises(RuntimeError):
                    driver.primary_report(path, root, driver.POSITIVE, "positive")

    def test_primary_junit_foreign_module_context_duplicate_or_skipped_cases_are_rejected(self):
        for xml in [
            '<testcase classname="Foreign" name="ПроверкаСуммы" context="Сервер"/>',
            '<testcase classname="Тесты_NativeMain" name="НеПроверкаСуммы" context="Сервер"/>',
            '<testcase classname="Тесты_NativeMain" name="ПроверкаСуммы" context="Клиент"/>',
            '<testcase classname="Тесты_NativeMain" name="ПроверкаСуммы" context="Сервер"><skipped/></testcase>',
            '<testcase/><testcase/>',
        ]:
            with self.subTest(xml=xml), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                path = self.report(root, driver.POSITIVE)
                Path(driver.read(path)["junit_xml_path"]).write_text('<testsuite>' + xml + '</testsuite>', encoding="utf-8")
                with self.assertRaises(RuntimeError):
                    driver.primary_report(path, root, driver.POSITIVE, "positive")

    def test_extension_or_external_primary_result_is_rejected(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = self.report(root, driver.POSITIVE, project=driver.ORACLE)
            with self.assertRaises(RuntimeError):
                driver.primary_report(path, root, driver.POSITIVE, "positive")
            foreign = root / "result.json"
            driver.harness.write(foreign, driver.read(path))
            with self.assertRaises(RuntimeError):
                driver.primary_report(foreign, root, driver.POSITIVE, "positive")

    def test_cancel_requires_process_cancelled_receipt_and_makes_no_junit_success_claim(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            path = self.report(root, driver.CANCEL, cancelled=True)
            result = driver.primary_report(path, root, driver.CANCEL, "cancel")
            self.assertNotIn("junit_sha256", result)
            body = driver.read(path)
            body["error_code"] = "STARTUP_TIMEOUT"
            driver.harness.write(path, body)
            with self.assertRaises(RuntimeError):
                driver.primary_report(path, root, driver.CANCEL, "cancel")

    def test_live_verification_requires_explicit_client_authorization_before_any_io(self):
        with mock.patch.object(driver, "read", side_effect=AssertionError("unexpected session read")):
            with self.assertRaises(RuntimeError):
                driver.verify(Path("missing.json"))

    def test_client_creates_transcript_directory_before_http_and_persists_raw_response_and_session(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / "security").mkdir()
            (root / "security/bearer-token").write_text("fixture-token", encoding="ascii")
            output = root / "main-acceptance"
            output.mkdir()
            session = {"output": str(root), "http_helper": "fixture-http.py", "mcp_endpoint": "http://127.0.0.1:1234/mcp"}
            raw = {"jsonrpc": "2.0", "id": 1, "result": {"protocolVersion": "2025-06-18"}}
            directories_at_send = []
            helper = mock.Mock()

            def post(*args):
                directories_at_send.append((output / "mcp").is_dir())
                return raw, "native-fixture-session"

            helper._post.side_effect = post
            with mock.patch.object(driver.harness, "load", return_value=helper):
                client = driver.Client(session, output)
                self.assertEqual(raw, client.request("initialize", {"capabilities": {}}))
            transcript = driver.read(output / "mcp/0001.json")
            self.assertEqual([True], directories_at_send)
            self.assertEqual(raw, transcript["response"])
            self.assertEqual({"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"capabilities": {}}},
                             transcript["request"])
            self.assertEqual("native-fixture-session", client.mcp_session)

    def test_pure_session_identity_then_cold_registration_gap_precede_any_mutation(self):
        class ReadyForMutation(RuntimeError):
            pass

        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary)
            self.fixture(output)
            session_file = output / "result.json"
            driver.harness.write(session_file, {"output": str(output), "status": "running", "package_version": "fixture",
                                                "archive_sha256": "a" * 64, "mcp_endpoint": "http://127.0.0.1:1234/mcp"})
            events = []
            client = mock.Mock()
            client.initialize.side_effect = lambda _: events.append("initialized")
            states = [None, [], [{"name": driver.MAIN, "state": "ready"}],
                      [{"name": driver.MAIN, "state": "ready"}, {"name": driver.ORACLE, "state": "loading"}],
                      [{"name": driver.MAIN, "state": "ready"}, {"name": driver.ORACLE, "state": "ready"}]]

            def health(url, timeout):
                events.append("health")
                self.assertTrue(url.endswith("/health/ready"))
                projects = states.pop(0)
                if projects is None:
                    raise driver.urllib.error.URLError("MCP listener is still starting")
                body = io.BytesIO(json.dumps({"projects": projects}).encode("utf-8"))
                if len(states) == 3:
                    raise driver.urllib.error.HTTPError(url, 503, "registration pending", {}, body)
                return body

            opener = mock.Mock()
            opener.open.side_effect = health

            def identity(*args, **kwargs):
                events.append("identity")
                self.assertEqual("session-identity", args[1], "identity must not query hardcoded runtime-binding projects")
                client.worker.assert_not_called()
                evidence = output / "identity.json"
                evidence.write_text('{"passed":true}')
                return evidence, {"passed": True}

            def mutation(name, arguments):
                events.append(name)
                self.assertEqual("connect_infobase", name)
                self.assertEqual([], states, "native mutation must wait for both registered ready models")
                self.assertEqual(["identity"] + ["health"] * 5 + ["initialized", "connect_infobase"], events)
                client.worker.assert_not_called()
                raise ReadyForMutation("stop immediately before the first native mutation")

            client.call.side_effect = mutation

            with mock.patch.object(driver, "Client", return_value=client), \
                    mock.patch.object(driver.urllib.request, "build_opener", return_value=opener), \
                    mock.patch.object(driver.native.time, "sleep"), \
                    mock.patch.object(driver.native, "client_details", return_value=[]), \
                    mock.patch.object(driver.probe, "send", side_effect=identity):
                with self.assertRaises(ReadyForMutation):
                    driver.verify(session_file, allow_client_window=True)
            self.assertEqual(["identity"] + ["health"] * 5 + ["initialized", "connect_infobase"], events)

    def test_verify_stops_at_terminal_worker_before_gate_and_saves_exact_failure(self):
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary)
            self.fixture(output)
            session_file = output / "result.json"
            driver.harness.write(session_file, {"output": str(output), "status": "running", "package_version": "fixture",
                                                "archive_sha256": "a" * 64, "mcp_endpoint": "http://127.0.0.1:1234/mcp"})
            status = {"job_id": "owned-job", "status": "FAILED", "elapsed_ms": 274}
            terminal = {**status, "result": {"error_code": "PROVIDER_TRANSPORT", "diagnostic": "fixture provider rejected delivery"}}
            client_type = driver.Client
            client = mock.Mock()
            client.output = output / "main-acceptance"
            client.wait_for_pretest_gate.side_effect = lambda job, gate: client_type.wait_for_pretest_gate(client, job, gate)
            client.terminal.return_value = terminal

            def worker(arguments):
                if arguments["action"] == "submit":
                    return {"job_id": "owned-job"}
                return terminal if arguments["action"] == "result" else status

            client.worker.side_effect = worker

            def call(name, arguments, **options):
                if name == "run_yaxunit_tests":
                    self.report(output, driver.POSITIVE, failed=True)
                return {**self.state(), "updated": True}

            client.call.side_effect = call
            health = mock.Mock()
            health.open.side_effect = lambda *args, **kwargs: io.BytesIO(json.dumps({"projects": [
                {"name": name, "state": "ready"} for name in [driver.MAIN, driver.ORACLE]]}).encode("utf-8"))
            probe_file = output / "identity.json"
            probe_file.write_text('{"passed":true}')

            def wait(predicate, timeout, criterion):
                value = predicate()
                if not value:
                    raise TimeoutError(criterion)
                return value

            with mock.patch.object(driver, "Client", return_value=client), \
                    mock.patch.object(driver.urllib.request, "build_opener", return_value=health), \
                    mock.patch.object(driver.probe, "send", return_value=(probe_file, {"passed": True,
                                      "native_main_bootstrap": {"updated": True}})), \
                    mock.patch.object(driver, "checkpoint", return_value={name: self.state() for name in [driver.MAIN, driver.ORACLE]}), \
                    mock.patch.object(driver.native, "wait_until", side_effect=wait), \
                    mock.patch.object(driver.native, "owned_clients", return_value=[]), \
                    mock.patch.object(driver.native, "client_details", return_value=[]):
                with self.assertRaisesRegex(RuntimeError, "owned main worker became FAILED before its pre-test gate"):
                    driver.verify(session_file, allow_client_window=True)
            diagnostic = output / "main-acceptance/pre-test-worker-terminal.json"
            self.assertEqual({"job_id": "owned-job", "phase": "before_pre_test_gate", "worker_status": status,
                              "worker_result": terminal}, driver.read(diagnostic))
            result = driver.read(output / "main-acceptance/result.json")
            self.assertEqual("failed", result["status"])
            self.assertEqual({"path": str(diagnostic), "sha256": driver.harness.sha(diagnostic)}, result["pre_test_worker_terminal"])
            self.assertEqual([], result["cases"])
            self.assertFalse((output / "mock-requests/main-delivery/release.json").exists())

    def test_gate_wait_observes_running_worker_and_retains_original_timeout(self):
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary)
            client = object.__new__(driver.Client)
            client.output = output
            client.worker = mock.Mock(return_value={"status": "RUNNING"})
            gate = output / "gate"
            gate.mkdir()
            waits = []

            def wait(predicate, timeout, criterion):
                waits.append((timeout, criterion))
                self.assertFalse(predicate())
                (gate / "ready.json").write_text('{"phase":"waiting"}')
                self.assertTrue(predicate())

            with mock.patch.object(driver.native, "wait_until", side_effect=wait):
                client.wait_for_pretest_gate("owned-job", gate)
            self.assertEqual([(150, "the actual main delivery did not reach its pre-test gate")], waits)
            self.assertEqual([mock.call({"action": "status", "job_id": "owned-job"})] * 2, client.worker.call_args_list)
            self.assertFalse((gate / "release.json").exists())
            self.assertFalse((output / "pre-test-worker-terminal.json").exists())

    def test_gate_wait_saves_terminal_status_even_when_result_cannot_be_read(self):
        with tempfile.TemporaryDirectory() as temporary:
            output = Path(temporary)
            client = object.__new__(driver.Client)
            client.output = output
            client.worker = mock.Mock(side_effect=[{"status": "FAILED", "job_id": "owned-job"}, ValueError("result unavailable")])
            with self.assertRaisesRegex(RuntimeError, "owned main worker became FAILED before its pre-test gate"):
                client.wait_for_pretest_gate("owned-job", output / "absent-gate")
            diagnostic = driver.read(output / "pre-test-worker-terminal.json")
            self.assertEqual({"status": "FAILED", "job_id": "owned-job"}, diagnostic["worker_status"])
            self.assertEqual({"type": "ValueError", "message": "result unavailable"}, diagnostic["result_error"])

    def delivery(self, project, before, after):
        pin = {"target_binding": after["target_binding"], "generation_id": after["generation_id"],
               **driver.source_identity.fields(after["source_receipt"])}
        receipt = {"native_result": {"engine": "EDT.OnDemandSynchronizationStrategy.doUpdateInfobase", "updated": True,
                                     "update_mode": "incremental", "delivery_scope": "main_configuration", "project_name": driver.MAIN,
                                     "target_binding": before["target_binding"], "generation_before": before["generation_id"]},
                   "expected_delivery": pin, "policy": {"mode": "native_configuration", "target_binding": before["target_binding"],
                   **driver.source_identity.fields(before["source_receipt"], initial=True), "initial_generation_id": before["generation_id"]},
                   "generation_lineage": [{"generation_before": before["generation_id"], "generation_after": after["generation_id"]}],
                   "initial_observation": before, "protected_source_sha256": "d" * 64}
        return {"status": "COMPLETED", "result": {"verification": {"complete": True, "project_path": str(project),
                 "delivery_receipt": receipt, "expected_delivery": pin}}}

    def test_terminal_polling_uses_the_same_bounded_interval(self):
        client = object.__new__(driver.Client)
        client.worker = mock.Mock(side_effect=[{"status": "RUNNING"}, {"status": "COMPLETED"}, {"result": "current"}])
        with mock.patch.object(driver.time, "monotonic", side_effect=[10, 10.1, 10.2, 10.3]), \
                mock.patch.object(driver.time, "sleep") as sleep:
            self.assertEqual({"result": "current"}, client.terminal("owned"))
        sleep.assert_called_once_with(2)

    def test_native_readiness_retries_only_the_known_initialization_failure(self):
        client = object.__new__(driver.Client)
        client.request = mock.Mock(return_value={"result": {"isError": True, "content": [
            {"type": "text", "text": "Error: native_delivery_identity_unavailable"}]}})
        self.assertFalse(client.native_readiness("Main")["snapshot_stable"])
        client.request.return_value = {"error": {"code": -32602, "message": "invalid request"}}
        with self.assertRaisesRegex(RuntimeError, "MCP protocol"):
            client.native_readiness("Main")
        client.request.return_value = {"result": {"isError": True, "content": [{"type": "text", "text": "other failure"}]}}
        with self.assertRaisesRegex(RuntimeError, "MCP tool"):
            client.native_readiness("Main")

    def test_versioned_delivery_uses_independent_python_content_codec(self):
        with tempfile.TemporaryDirectory() as temporary:
            project = Path(temporary)
            (project / ".project").write_bytes(b"main")
            before, after = self.state(), self.state("new")
            for state in (before, after):
                state["source_receipt"] = {"complete": True, "source_identity": driver.source_identity.identity({})}
            after["source_receipt"]["source_identity"] = driver.source_identity.from_files(project, [".project"])
            sources = driver.source_manifest(project)
            valid = self.delivery(project, before, after)
            pin, _ = driver.verify_delivery(valid, before, after, sources)
            self.assertIn("source_identity", pin)
            wrong = copy.deepcopy(valid)
            after["source_receipt"]["source_identity"]["sha256"] = "f" * 64
            wrong["result"]["verification"]["expected_delivery"]["source_identity"]["sha256"] = "f" * 64
            with self.assertRaisesRegex(RuntimeError, "independent Python manifest codec"):
                driver.verify_delivery(wrong, before, after, sources)

    def test_delivery_verifier_requires_real_main_incremental_generation_and_exact_policy(self):
        with tempfile.TemporaryDirectory() as temporary:
            project = Path(temporary)
            (project / ".project").write_text("main")
            before, after = self.state(), self.state("new", "c" * 64)
            valid = self.delivery(project, before, after)
            sources = driver.source_manifest(project)
            metrics = {}
            driver.verify_delivery(valid, before, after, sources, source_manifest_metrics=metrics)
            self.assertEqual(len(sources), metrics["files"])
            self.assertEqual("independent_python_full_manifest", metrics["reader"])
            mutations = [
                ("engine", "EDT.reloadInfobase"), ("update_mode", "full"),
                ("delivery_scope", "extension"), ("generation_before", "foreign"),
                ("project_name", driver.ORACLE), ("target_binding", "foreign"),
            ]
            for key, value in mutations:
                wrong = copy.deepcopy(valid)
                wrong["result"]["verification"]["delivery_receipt"]["native_result"][key] = value
                with self.subTest(key=key), self.assertRaises(RuntimeError):
                    driver.verify_delivery(wrong, before, after, sources)

    def test_delivery_verifier_rejects_noop_generation_and_unassigned_source_changes(self):
        with tempfile.TemporaryDirectory() as temporary:
            project = Path(temporary)
            (project / ".project").write_text("main")
            before, after = self.state(), self.state("new", "c" * 64)
            valid = self.delivery(project, before, after)
            sources = driver.source_manifest(project)
            with self.assertRaises(RuntimeError):
                driver.verify_delivery(self.delivery(project, before, before), before, before, sources)
            (project / ".project").write_text("foreign edit")
            with self.assertRaises(RuntimeError):
                driver.verify_delivery(valid, before, after, sources)


if __name__ == "__main__":
    unittest.main()

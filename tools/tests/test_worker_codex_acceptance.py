import importlib.util
import json
from pathlib import Path
import tempfile
import types
import unittest
from unittest import mock


specification = importlib.util.spec_from_file_location("worker_codex_acceptance",
                Path(__file__).resolve().parents[1] / "run-worker-codex-acceptance.py")
module = importlib.util.module_from_spec(specification)
specification.loader.exec_module(module)


class WorkerCodexAcceptanceTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)

    def write(self, path, value):
        path.parent.mkdir(parents=True, exist_ok=True)
        module.acceptance.write(path, value)
        return path

    def test_monitor_matches_the_canonical_executable_behind_an_alias(self):
        import psutil
        selected = self.root / "alias/codex.exe"
        actual = str(self.root / "actual/codex.exe")
        connection = types.SimpleNamespace(raddr=types.SimpleNamespace(ip="127.0.0.1", port=10809),
                                           status="ESTABLISHED")
        child = types.SimpleNamespace(pid=7, exe=lambda: actual, create_time=lambda: 123,
                                      net_connections=lambda **_kwargs: [connection])
        parent = types.SimpleNamespace(children=lambda **_kwargs: [child])
        stop = mock.Mock()
        stop.wait.side_effect = [False, True]
        observed = []
        with mock.patch.object(psutil, "Process", return_value=parent), \
                mock.patch.object(module.os.path, "realpath", side_effect=lambda path: actual
                                  if str(path) in {str(selected), actual} else str(path)):
            module.monitor(1, selected, stop, observed)
        self.assertEqual(1, len(observed))
        self.assertEqual(7, observed[0]["pid"])
        self.assertEqual(10809, observed[0]["remote_port"])

    def turn_events(self, terminal="completed"):
        return [{"method": "turn/started", "host_observed_utc": "2026-11-09T08:00:01+00:00",
                 "params": {"threadId": "thread", "turn": {"id": "turn"}}},
                {"method": "turn/completed", "host_observed_utc": "2026-11-09T08:00:03+00:00",
                 "params": {"threadId": "thread", "turn": {"id": "turn", "status": terminal}}}]

    def session(self, terminal="completed"):
        return {"thread_id": "thread", "turn_id": "turn", "terminal_status": terminal, "requested_model": "chosen",
                "usage_status": "unavailable", "http_request_count_status": "unavailable"}

    def phase(self):
        return {"started": {"unix_s": 1794211200}, "finished": {"unix_s": 1794211204}}

    def identity(self, pid=10):
        return {"pid": pid, "started_utc": "2026-11-09T08:00:00+00:00"}

    def observation(self, pid=10, when=1794211202, address="127.0.0.1"):
        return {"pid": pid, "process_created": 1794211200, "observed_unix_s": when,
                "remote_address": address, "remote_port": 10809, "status": "ESTABLISHED"}

    def tool_events(self, name, identifier, path, source=None):
        arguments = {"path": path}
        if name == "write_file":
            arguments["content"] = source
        data = "saved" if name == "write_file" else "\n".join(
            str(index) + " | " + line for index, line in enumerate(source.splitlines(), 1))
        result = {"ok": True, "data": data}
        parameters = {"threadId": "thread", "turnId": "turn", "callId": identifier,
                      "tool": name, "arguments": arguments}
        return [{"method": "item/tool/call", "params": parameters},
                {"method": "host/toolResult", "callId": identifier, "result": result},
                {"method": "host/toolResultQueued", "callId": identifier},
                {"method": "item/completed", "params": {"threadId": "thread", "turnId": "turn", "item": {
                    "type": "dynamicToolCall", "id": identifier, "tool": name, "status": "completed",
                    "success": True, "contentItems": [{"type": "inputText", "text": json.dumps(result)}]}}}]

    def test_configuration_binds_existing_auth_and_proxy_without_reading_credentials(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / "run"
            (output / "providers").mkdir(parents=True)
            manifest = output / "providers/providers.json"
            manifest.write_text(json.dumps({"schema_version": 1, "providers": {}}), encoding="utf-8")
            executable = root / "codex.exe"
            executable.write_bytes(b"executable fixture")
            authentication = root / "auth"
            authentication.mkdir()
            (authentication / "auth.json").write_text("intentionally unreadable JSON", encoding="utf-8")
            settings = {"private_output_root": str(root), "executable": str(executable),
                        "codex_home": str(authentication), "proxy_uri": "http://127.0.0.1:10809", "model": "chosen"}
            module.configure({"codex_subscription": settings}, output)
            entry = json.loads(manifest.read_text(encoding="utf-8"))["providers"]["codex-subscription"]
            self.assertEqual("codex-app-server", entry["provider_source"])
            self.assertEqual(["chosen"], entry["models"])
            self.assertEqual("system-proxy", entry["network_route"])
            self.assertEqual("low", entry["reasoning_effort"])
            self.assertNotIn("intentionally unreadable JSON", manifest.read_text(encoding="utf-8"))
            settings["proxy_uri"] = "http://127.0.0.1:9999"
            with self.assertRaises(RuntimeError):
                module.configure({"codex_subscription": settings}, output)

    def test_output_must_be_below_the_private_root(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            private = root / "private"
            private.mkdir()
            profile = {"codex_subscription": {"private_output_root": str(private)}}
            for path in [root / "outside", private]:
                with self.subTest(path=path), self.assertRaises(RuntimeError):
                    module.private_output(profile, path)

    def test_transport_profile_rejects_each_unsupported_delivery_promise(self):
        module.validate_profile({"package_gate": "receipt.json"})
        for flag in module.UNSUPPORTED_FLAGS:
            with self.subTest(flag=flag), self.assertRaises(RuntimeError):
                module.validate_profile({"package_gate": "receipt.json", flag: True})
        with self.assertRaises(RuntimeError):
            module.validate_profile({})

    def test_route_requires_same_process_and_a_socket_during_the_owned_turn(self):
        baseline = self.observation()
        result = module.verify_route(self.turn_events(), self.session(), self.identity(), [baseline], self.phase())
        self.assertEqual(1, result["sample_count"])
        for observation in [self.observation(when=1794211200), self.observation(pid=99),
                            {**baseline, "process_created": 1794211000}, {**baseline, "status": "SYN_SENT"}]:
            with self.subTest(observation=observation), self.assertRaises(RuntimeError):
                module.verify_route(self.turn_events(), self.session(), self.identity(), [observation], self.phase())

    def test_route_rejects_direct_socket_even_with_valid_proxy_and_cancelled_turn(self):
        for terminal in ["completed", "interrupted"]:
            for pid in [10, 99]:
                with self.subTest(terminal=terminal, pid=pid), self.assertRaises(RuntimeError):
                    module.verify_route(self.turn_events(terminal), self.session(terminal), self.identity(),
                                        [self.observation(), self.observation(pid=pid, address="203.0.113.1")], self.phase())

    def test_route_rejects_foreign_session_wrong_terminal_and_outside_driver_phase(self):
        for mutation in ["thread", "turn", "terminal", "time", "order", "missing"]:
            events = self.turn_events()
            if mutation in {"thread", "turn"}:
                events[0]["params"]["threadId" if mutation == "thread" else "turnId"] = "foreign"
            elif mutation == "terminal":
                events[-1]["params"]["turn"]["status"] = "interrupted"
            elif mutation == "time":
                events[0]["host_observed_utc"] = "2026-11-09T07:59:00+00:00"
            elif mutation == "order":
                events.reverse()
            else:
                events.pop()
            with self.subTest(mutation=mutation), self.assertRaises(RuntimeError):
                module.verify_route(events, self.session(), self.identity(), [self.observation()], self.phase())

    def test_readback_requires_exact_write_then_delivered_read_and_server_acknowledgement(self):
        source = module.fixture.CONTINUATION_EXPECTED
        write = self.tool_events("write_file", "write", module.fixture.CONTINUATION_PATH, source)
        read = self.tool_events("read_file", "read", module.fixture.CONTINUATION_PATH, source)
        terminal = self.turn_events()[-1]
        result = module.verify_readback(write + read + [terminal], self.root)
        self.assertLess(result["write_delivered_index"], result["readback_delivered_index"])
        variants = {"no_read": write + [terminal], "wrong_order": read + write + [terminal],
                    "no_queued": write + read[:2] + read[3:] + [terminal],
                    "no_ack": write + read[:3] + [terminal],
                    "no_completion": write + read,
                    "wrong_target": write + self.tool_events("read_file", "read", "src/Other.bsl", source) + [terminal],
                    "wrong_read": write + self.tool_events("read_file", "read", module.fixture.CONTINUATION_PATH, "wrong") + [terminal]}
        for name, events in variants.items():
            with self.subTest(name=name), self.assertRaises(RuntimeError):
                module.verify_readback(events, self.root)

    def test_readback_rejects_server_ack_for_different_result_or_thread(self):
        source = module.fixture.CONTINUATION_EXPECTED
        for mutation in ["result", "thread", "failure"]:
            events = self.tool_events("write_file", "write", module.fixture.CONTINUATION_PATH, source)
            events += self.tool_events("read_file", "read", module.fixture.CONTINUATION_PATH, source)
            item = events[-1]["params"]["item"]
            if mutation == "result":
                item["contentItems"][0]["text"] = json.dumps({"ok": True, "data": "wrong"})
            elif mutation == "thread":
                events[-1]["params"]["threadId"] = "foreign"
            else:
                item["success"] = False
            events.append(self.turn_events()[-1])
            with self.subTest(mutation=mutation), self.assertRaises(RuntimeError):
                module.verify_readback(events, self.root)

    def test_usage_snapshot_matches_primary_events_without_per_handoff_allocation(self):
        module.verify_usage_snapshot([], self.session())
        total = {"inputTokens": 10, "outputTokens": 2, "totalTokens": 12, "cachedInputTokens": 4}
        event = {"method": "thread/tokenUsage/updated", "params": {
            "threadId": "thread", "turnId": "turn", "tokenUsage": {"total": total}}}
        session = {**self.session(), "usage_status": "reported_at_close", "reported_usage": total}
        module.verify_usage_snapshot([event], session)
        for changed in [{**session, "reported_usage": {}}, self.session()]:
            with self.subTest(session=changed), self.assertRaises(RuntimeError):
                module.verify_usage_snapshot([event], changed)
        malformed = {"method": "thread/tokenUsage/updated", "params": {
            "threadId": "thread", "turnId": "turn", "tokenUsage": {"total": {"inputTokens": -1}}}}
        module.verify_usage_snapshot([malformed], {**self.session(), "usage_status": "invalid"})

    def test_stopped_process_check_handles_pid_reuse_and_refuses_original_live_process(self):
        process = mock.Mock()
        process.create_time.return_value = 1794211190
        psutil = types.SimpleNamespace(Process=mock.Mock(return_value=process), NoSuchProcess=ProcessLookupError)
        with mock.patch.dict("sys.modules", {"psutil": psutil}):
            self.assertTrue(module.stopped_processes([self.identity()], timeout=0)[0]["pid_reused"])
            process.create_time.return_value = 1794211200
            with self.assertRaises(RuntimeError):
                module.stopped_processes([self.identity()], timeout=0)
            psutil.Process.side_effect = ProcessLookupError
            self.assertTrue(module.stopped_processes([self.identity()], timeout=0)[0]["stopped"])

    def test_cancellation_audit_follows_source_and_all_six_process_checks(self):
        source = self.root / "src/Invoice.bsl"
        source.parent.mkdir()
        source.write_bytes(b"preserved\n")
        (self.root / "codex-provider").mkdir()
        preserved = {"src/Invoice.bsl": module.acceptance.sha(source)}
        worker = mock.Mock(return_value={"audited": True})
        cancelled = {"job_id": "cancel", "status": "CANCELLED", "metrics": {"durations_complete": True}}
        with mock.patch.object(module, "process_identities", return_value=[self.identity(i) for i in range(6)]), \
                mock.patch.object(module, "stopped_processes", return_value=[{"stopped": True}]) as stopped:
            self.assertTrue(module.audit_cancellation(worker, self.root, self.root, preserved, cancelled)["audited"])
            stopped.assert_called_once()
            argument = worker.call_args.args[0]
            self.assertEqual("audit", argument["action"])
            self.assertEqual("rejected", argument["audit"]["verdict"])
            self.assertTrue(argument["audit"]["state_verified"])
            self.assertEqual(module.acceptance.sha(self.root / "codex-provider/cancellation-verification.json"),
                             argument["audit"]["artifact_sha256"])
            worker.reset_mock()
            source.write_bytes(b"changed\r\n")
            with self.assertRaises(RuntimeError):
                module.audit_cancellation(worker, self.root, self.root, preserved, cancelled)
            worker.assert_not_called()

    def test_cancellation_never_clears_quarantine_while_any_process_remains(self):
        worker = mock.Mock()
        cancelled = {"job_id": "cancel", "status": "CANCELLED", "metrics": {}}
        with mock.patch.object(module, "process_identities", return_value=[self.identity(i) for i in range(6)]), \
                mock.patch.object(module, "stopped_processes", side_effect=RuntimeError("still running")):
            with self.assertRaises(RuntimeError):
                module.audit_cancellation(worker, self.root, self.root, {}, cancelled)
        worker.assert_not_called()

    def test_all_model_and_probe_identity_receipts_are_discovered(self):
        for job in ["one", "two", "three"]:
            root = self.root / "providers/codex-attempts" / (job + "-owned")
            self.write(root / "codex-process.json", self.identity())
            self.write(root / "configuration-probe/codex-process.json", self.identity(20))
        self.assertEqual(6, len(module.process_identities(self.root)))

    def test_freeze_pins_profile_helpers_and_cli_without_reading_auth(self):
        paths = {}
        for name in ["plan", "package_gate", "mock_provider", "http_helper", "lifecycle_helper"]:
            path = self.root / (name + ".json")
            path.write_text("owned fixture", encoding="utf-8")
            paths[name] = str(path)
        executable = self.root / "codex.exe"
        executable.write_bytes(b"binary fixture")
        profile = {**paths, "codex_subscription": {"executable": str(executable), "codex_home": "unread/auth"}}
        profile_file = self.write(self.root / "profile.json", profile)
        with mock.patch.object(module.subprocess, "run", return_value=types.SimpleNamespace(stdout="codex-cli fixture\n")) as version:
            manifest, contents = module.frozen_inputs(profile_file, profile)
        version.assert_called_once()
        self.assertEqual([str(executable), "--version"], version.call_args.args[0])
        self.assertEqual("codex-cli fixture", manifest["cli"]["version"])
        self.assertFalse(manifest["credential_files_read"])
        with mock.patch.object(module.subprocess, "run") as version:
            with self.assertRaises(RuntimeError):
                module.frozen_inputs(profile_file, {**profile, "changed_setting": True})
            version.assert_not_called()
        output = self.root / "run"
        output.mkdir()
        module.stage_inputs(output, manifest, contents)
        module.verify_inputs(output, manifest)
        for path in [profile_file, executable]:
            original = path.read_bytes()
            path.write_bytes(b"changed")
            with self.subTest(path=path), self.assertRaises(RuntimeError):
                module.verify_inputs(output, manifest)
            path.write_bytes(original)

    def test_finalizer_compares_all_three_persisted_metrics_and_session_snapshots(self):
        names = ["worker-result.json", "continuation-result.json", "cancel-result.json"]
        for index, name in enumerate(names):
            observed = {"job_id": "job" + str(index), "status": "CANCELLED" if index == 2 else "COMPLETED",
                        "metrics": {"model_requests": index + 1},
                        "result": {"verification": {"model_session": self.session()}}}
            self.write(self.root / "codex-provider" / name, observed)
            self.write(self.root / "workspace/.metadata/.plugins/com.codepilot1c.core/worker" / (observed["job_id"] + ".json"), observed)
            processes = self.root / "providers/codex-attempts" / (observed["job_id"] + "-owned")
            self.write(processes / "codex-process.json", self.identity())
            self.write(processes / "configuration-probe/codex-process.json", self.identity(20))
        self.write(self.root / "codex-provider/result.json", {"status": "passed"})
        self.write(self.root / "package-installation.json", {"version": "fixture"})
        with mock.patch.object(module, "process_identities", return_value=[self.identity(i) for i in range(6)]), \
                mock.patch.object(module, "stopped_processes", return_value=[{"stopped": True}]), \
                mock.patch.object(module, "verify_inputs"):
            self.write(self.root / "frozen-inputs.json", {})
            self.assertEqual("passed", module.finalize(self.root, {"status": "passed"}, {"cli": {}})["status"])
            closure = json.loads((self.root / "codex-closure.json").read_text(encoding="utf-8"))
            self.assertEqual(3, len(closure["persistence_checks"]))
            path = self.root / "workspace/.metadata/.plugins/com.codepilot1c.core/worker/job2.json"
            mutated = json.loads(path.read_text(encoding="utf-8"))
            mutated["metrics"]["model_requests"] = 99
            self.write(path, mutated)
            self.assertEqual("failed", module.finalize(self.root, {"status": "passed"}, {"cli": {}})["status"])

    def test_invalid_profile_fails_before_starting_cli_or_shared_acceptance(self):
        profile = self.write(self.root / "profile.json", {"verify_controlled_delivery": True})
        with mock.patch.object(module.subprocess, "run") as process, mock.patch.object(module.acceptance, "run") as shared:
            with self.assertRaises(RuntimeError):
                module.run(profile, self.root / "output")
        process.assert_not_called()
        shared.assert_not_called()

    def test_execute_audits_cancel_after_actual_readback_and_detects_library_byte_change(self):
        for mutate_library in [False, True]:
            with self.subTest(mutate_library=mutate_library):
                output = self.root / ("mutated" if mutate_library else "normal")
                output.mkdir()
                executable = output / "codex.exe"
                executable.write_bytes(b"fixture")
                profile = {"project_name": "WorkerPilot", "codex_subscription": {
                    "private_output_root": str(self.root), "model": "chosen", "executable": str(executable)}}
                self.write(output / "result.json", {"edt_pid": 123})
                project = output / "projects/WorkerPilot"
                (project / "src").mkdir(parents=True)
                (project / module.fixture.CONTINUATION_PATH).write_bytes(module.fixture.CONTINUATION_SOURCE.encode())
                (project / module.fixture.LIBRARY_PATH).write_bytes(module.fixture.LIBRARY_SOURCE.encode())
                self.write(project / "worker-context.json", {})
                context = {"fixture": "context"}
                calls = []
                jobs = iter(["question", "continued", "cancelled"])

                def worker(arguments):
                    calls.append(arguments)
                    if arguments["action"] == "submit":
                        return {"job_id": next(jobs)}
                    return {"saved": True}

                def terminal(job_id):
                    if job_id == "continued":
                        (project / module.fixture.CONTINUATION_PATH).write_bytes(module.fixture.CONTINUATION_EXPECTED.encode())
                        if mutate_library:
                            (project / module.fixture.LIBRARY_PATH).write_bytes(module.fixture.LIBRARY_SOURCE.replace("\n", "\r\n").encode())
                    status = {"question": "WAITING_ARCHITECT", "continued": "COMPLETED", "cancelled": "CANCELLED"}[job_id]
                    return {"job_id": job_id, "status": status, "specification_sha256": "a" * 64,
                            "inputs_after": {}, "context_before": context, "context_after": context,
                            "metrics": {"durations_complete": True}, "result": {
                                "execution_info": {"model": "chosen"},
                                "question": {"question_id": "q", "api": "RecalculateInvoice"}}}

                def verified(owned_output, attempt, observations, phase, expected):
                    if attempt["job_id"] == "question":
                        events = self.tool_events("read_file", "library", module.fixture.LIBRARY_PATH, module.fixture.LIBRARY_SOURCE)
                        events.append({"method": "item/tool/call", "params": {"tool": "ask_architect"}})
                    elif attempt["job_id"] == "continued":
                        events = self.tool_events("write_file", "write", module.fixture.CONTINUATION_PATH, module.fixture.CONTINUATION_EXPECTED)
                        events += self.tool_events("read_file", "read", module.fixture.CONTINUATION_PATH, module.fixture.CONTINUATION_EXPECTED)
                        events.append(self.turn_events()[-1])
                    else:
                        events = []
                    return {"job_id": attempt["job_id"]}, events

                with mock.patch.object(module.threading, "Thread"), \
                        mock.patch.object(module, "verify_attempt", side_effect=verified), \
                        mock.patch.object(module, "await_started_proxy"), \
                        mock.patch.object(module, "process_identities", return_value=[self.identity(i) for i in range(6)]), \
                        mock.patch.object(module, "stopped_processes", return_value=[{"stopped": True}]):
                    if mutate_library:
                        with self.assertRaises(RuntimeError):
                            module.execute(worker, None, terminal, output, profile)
                        self.assertFalse(any(call["action"] == "audit" for call in calls))
                    else:
                        result = module.execute(worker, None, terminal, output, profile)
                        self.assertEqual("passed", result["status"])
                        self.assertEqual("audit", calls[-1]["action"])
                        self.assertTrue(calls[-1]["audit"]["state_verified"])
                        self.assertEqual(result["library_sha256_before"], result["library_sha256_after"])
                        submissions = [call["specification"] for call in calls if call["action"] == "submit"]
                        self.assertEqual([12, 12, 12], [item["max_steps"] for item in submissions])
                        self.assertTrue(all(item["timeout_ms"] == 300000 for item in submissions))

    def test_finalizer_still_emits_failed_closure_and_checks_inputs_after_process_error(self):
        with mock.patch.object(module, "stopped_processes", side_effect=RuntimeError("process remains")), \
                mock.patch.object(module, "verify_inputs", side_effect=RuntimeError("input changed")):
            outcome = module.finalize(self.root, {"status": "passed"}, {})
        self.assertEqual("failed", outcome["status"])
        closure = json.loads((self.root / "codex-closure.json").read_text(encoding="utf-8"))
        self.assertEqual(["processes_and_persistence", "inputs"], [item["stage"] for item in closure["errors"]])
        self.assertIsNone(closure["http_request_count"])

    def test_cancellation_waits_for_model_pid_proxy_sample_inside_actual_started_turn(self):
        directory = self.root / "providers/codex-attempts/cancel-owned"
        self.write(directory / "codex-process.json", self.identity())
        (directory / "codex-events.ndjson").write_text(json.dumps(self.turn_events()[0]) + "\n", encoding="utf-8")
        observations = [self.observation(pid=99), self.observation(when=1794211200)]
        with mock.patch.object(module.time, "monotonic", side_effect=[0, 0, 0.02]), \
                mock.patch.object(module.time, "sleep", side_effect=lambda seconds: observations.append(self.observation())) as sleep:
            module.await_started_proxy(self.root, "cancel", observations, timeout=1)
        sleep.assert_called_once()

    def test_run_finalizes_prelaunch_failure_and_preserves_existing_primary_diagnostics(self):
        profile = {"package_gate": "receipt", "codex_subscription": {"private_output_root": str(self.root)}}
        profile_file = self.write(self.root / "profile.json", profile)
        output = self.root / "run"

        def failed_shared(*arguments, **options):
            self.write(output / "result.json", {"status": "starting", "edt_pid": 123, "original_error": "retained"})
            raise OSError("fixture setup failure")

        with mock.patch.object(module, "frozen_inputs", return_value=({}, {})), \
                mock.patch.object(module.acceptance, "run", side_effect=failed_shared), \
                mock.patch.object(module, "finalize", side_effect=lambda directory, outcome, manifest: outcome) as finalizer:
            outcome = module.run(profile_file, output)
        finalizer.assert_called_once()
        self.assertEqual("failed", outcome["status"])
        self.assertEqual(123, outcome["edt_pid"])
        self.assertEqual("retained", outcome["original_error"])
        self.assertEqual("OSError", outcome["driver_failure"]["error_type"])


if __name__ == "__main__":
    unittest.main()

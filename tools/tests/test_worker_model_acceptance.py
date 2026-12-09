import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(Path(__file__).parents[1]))
specification = importlib.util.spec_from_file_location("worker_model_acceptance", Path(__file__).parents[1] / "run-worker-model-acceptance.py")
module = importlib.util.module_from_spec(specification)
specification.loader.exec_module(module)


class WorkerModelAcceptanceTest(unittest.TestCase):
    def test_provider_preferences_decode_eclipse_escapes_and_preserve_json_escapes(self):
        import json
        providers = [{"id": "fixture", "baseUrl": "http://127.0.0.1:1234/v1",
            "name": "Проверка \"имени\"", "path": "C:\\private\\provider"}]
        stored = json.dumps(providers, ensure_ascii=True).replace("\\", "\\\\")
        stored = stored.replace(":", "\\:").replace("=", "\\=")
        self.assertEqual(providers, module.provider_preferences(stored))

    def test_subscription_configuration_can_repeat_after_eclipse_saved_preferences(self):
        import json
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / "private-run"
            (output / "providers").mkdir(parents=True)
            module.acceptance.configure_fixture_provider(output, "http://127.0.0.1:1234/v1", "fixture-model", "codepilot")
            profile = {"codepilot_glm_subscription": {"private_output_root": str(root)}}
            with mock.patch.object(module, "subscription_key", return_value="synthetic-subscription-key"):
                module.configure_subscription(profile, output)
                prefs = output / "workspace/.metadata/.plugins/org.eclipse.core.runtime/.settings/com.codepilot1c.core.prefs"
                prefs.write_text(prefs.read_text(encoding="ascii").replace(":", "\\:"), encoding="ascii")
                module.configure_subscription(profile, output)
            line = next(line for line in prefs.read_text(encoding="ascii").splitlines()
                if line.startswith("llm.providers="))
            providers = module.provider_preferences(line.split("=", 1)[1])
            self.assertEqual(["fixture", module.GLM_PROVIDER_ID], [value["id"] for value in providers])

    def test_subscription_configuration_preserves_other_workspace_preferences(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / "private-run"
            (output / "providers").mkdir(parents=True)
            module.acceptance.configure_fixture_provider(output, "http://127.0.0.1:1234/v1", "fixture-model", "codepilot")
            prefs = output / "workspace/.metadata/.plugins/org.eclipse.core.runtime/.settings/com.codepilot1c.core.prefs"
            extra = "llm.activeProviderId=fixture\nchat.profileId=code\ntheme=dark\n"
            prefs.write_text(prefs.read_text(encoding="ascii") + extra, encoding="ascii")
            profile = {"codepilot_glm_subscription": {"private_output_root": str(root)}}
            with mock.patch.object(module, "subscription_key", return_value="synthetic-subscription-key"):
                module.configure_subscription(profile, output)
            self.assertTrue(prefs.read_text(encoding="ascii").endswith(extra))
            provider_line = next(line for line in prefs.read_text(encoding="ascii").splitlines()
                                 if line.startswith("llm.providers="))
            providers = __import__("json").loads(provider_line.split("=", 1)[1])
            self.assertEqual(["fixture", module.GLM_PROVIDER_ID], [value["id"] for value in providers])

    def test_subscription_configuration_uses_existing_key_only_in_the_owned_private_workspace(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / "private-run"
            (output / "providers").mkdir(parents=True)
            store = root / "credentials.yaml"
            store.write_text('refs:\n  fixture-key-ref: "synthetic-subscription-key"\n')
            profile = {"codepilot_glm_subscription": {"private_output_root": str(root),
                       "credential_store": str(store), "key_ref": "fixture-key-ref"}}
            module.acceptance.configure_fixture_provider(output, "http://127.0.0.1:1234/v1", "fixture-model", "codepilot")
            module.configure_subscription(profile, output)
            manifest = __import__("json").loads((output / "providers/providers.json").read_text())
            entry = manifest["providers"][module.GLM_PROVIDER_ID]
            self.assertEqual("direct", entry["network_route"])
            self.assertEqual([module.GLM_MODEL], entry["models"])
            module.scrub_subscription_bootstrap(profile, output)
            prefs = output / "workspace/.metadata/.plugins/org.eclipse.core.runtime/.settings/com.codepilot1c.core.prefs"
            self.assertNotIn("synthetic-subscription-key", prefs.read_text())
            self.assertIn("synthetic-subscription-key", store.read_text())

    def test_subscription_setup_refuses_an_output_outside_the_private_root_before_reading_credentials(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            private = root / "private"
            private.mkdir()
            profile = {"codepilot_glm_subscription": {"private_output_root": str(private)}}
            with mock.patch.object(module, "subscription_key", side_effect=AssertionError("credential read")):
                with self.assertRaises(RuntimeError):
                    module.configure_subscription(profile, root / "outside")

    def test_subscription_cleanup_detects_plaintext_in_an_unexpected_result_file(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            output = root / "private-run"
            output.mkdir()
            (output / "subscription-bootstrap.json").write_text("{}")
            (output / "unexpected.log").write_text("synthetic-subscription-key")
            profile = {"codepilot_glm_subscription": {"private_output_root": str(root)}}
            with mock.patch.object(module, "subscription_key", return_value="synthetic-subscription-key"):
                with self.assertRaises(RuntimeError):
                    module.scrub_subscription_bootstrap(profile, output)

    def test_adapter_bind_failure_still_seals_and_closes_its_provider(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            helper = mock.Mock()
            helper.utc_now.return_value = "fixture-time"
            helper.route_info = {}
            configuration = {"audit_helper": "fixture.py", "proxy_uri": "http://127.0.0.1:10809",
                             "spend_limit_usd": "0.50", "input_price_per_million": "0.50",
                             "output_price_per_million": "2.00"}
            with mock.patch.object(module, "load_helper"), \
                    mock.patch.object(module, "RoutedAuditHelper", return_value=helper), \
                    mock.patch.object(module, "RecordingProvider") as provider_type, \
                    mock.patch.object(module, "make_server", side_effect=OSError("fixture bind error")):
                with self.assertRaisesRegex(OSError, "bind error"):
                    module.execute(None, None, None, output, {"real_provider": configuration})
            provider_type.return_value.close.assert_called_once_with()
            self.assertTrue((output / "real-provider/budget.json.sealed").is_file())

    def test_synthetic_library_is_prepared_only_under_the_owned_project(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            project = output / "projects" / "WorkerPilot"
            (project / "src").mkdir(parents=True)
            self.assertEqual([], module.prepare(output, output))
            self.assertEqual(module.LIBRARY_SOURCE, (project / module.LIBRARY_PATH).read_text())

    def test_assignment_pins_the_bsp_like_source_and_grants_only_reading(self):
        with tempfile.TemporaryDirectory() as directory:
            project = Path(directory)
            (project / "src").mkdir()
            (project / "worker-context.json").write_text("artificial fixture")
            (project / module.LIBRARY_PATH).write_text(module.LIBRARY_SOURCE)
            assignment = module.assignment(project, "src/Module.bsl")
            self.assertEqual(2, assignment["schema_version"])
            self.assertEqual([], assignment["write_files"])
            self.assertEqual([], assignment["tests"])
            self.assertEqual({"status": "applicable", "source_ids": ["synthetic-library"]},
                             assignment["context_evidence"]["bsp"])
            source = next(item for item in assignment["context_sources"] if item["id"] == "synthetic-library")
            self.assertEqual(module.acceptance.sha(project / module.LIBRARY_PATH), source["sha256"])

    def test_continuation_requires_the_exact_approved_target_and_unchanged_library(self):
        for mutation in [None, "target", "library", "line_endings", "library_line_endings"]:
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as directory:
                project = Path(directory)
                (project / "src").mkdir()
                (project / "worker-context.json").write_text("artificial fixture")
                library = project / module.LIBRARY_PATH
                library.write_bytes(module.LIBRARY_SOURCE.encode("utf-8"))
                target = project / module.CONTINUATION_PATH
                target.write_text(module.CONTINUATION_SOURCE, newline="\n")
                specification = {"assignment": module.assignment(project, module.CONTINUATION_PATH),
                                 "allowed_tools": ["read_file", "write_file", "ask_architect"]}
                waiting = {"job_id": "first", "specification_sha256": "a" * 64,
                           "result": {"question": {"question_id": "question"}},
                           "inputs_after": {"fixture": "hash"}, "context_after": {"fixture": "context"}}
                worker = mock.Mock(return_value={"job_id": "continued"})

                def terminal(job_id):
                    self.assertEqual("continued", job_id)
                    content = "incorrect target" if mutation == "target" else module.CONTINUATION_EXPECTED
                    if mutation == "line_endings":
                        content = content.replace("\n", "\r\n")
                    target.write_text(content, newline="\n")
                    if mutation == "library":
                        library.write_text("changed library")
                    if mutation == "library_line_endings":
                        library.write_bytes(module.LIBRARY_SOURCE.replace("\n", "\r\n").encode("utf-8"))
                    return {"status": "COMPLETED", "context_before": waiting["context_after"],
                            "context_after": waiting["context_after"]}

                if mutation is None:
                    completed = module.continue_after_architect(worker, terminal, project, specification, waiting, project)
                    self.assertEqual("COMPLETED", completed["status"])
                    answer = worker.call_args_list[0].args[0]
                    resumed = worker.call_args_list[1].args[0]["specification"]
                    self.assertEqual([module.CONTINUATION_PATH], answer["answer"]["revised_assignment"]["write_files"])
                    self.assertEqual(specification["allowed_tools"], resumed["allowed_tools"])
                    self.assertEqual([], specification["assignment"]["write_files"])
                else:
                    with self.assertRaises(RuntimeError):
                        module.continue_after_architect(worker, terminal, project, specification, waiting, project)


if __name__ == "__main__":
    unittest.main()

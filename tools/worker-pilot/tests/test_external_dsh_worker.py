"""Controlled launcher fixtures. No real DSH profile, Hermes lock, authentication or process is used."""
from pathlib import Path
import importlib.util
import io
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import types
import unittest
from unittest.mock import patch
import uuid


def denied_network(*args, **kwargs):
    raise AssertionError("SYNTHETIC_NETWORK_DENIED")


PRODUCT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("dsh_controller_fixture", PRODUCT / "external_dsh_worker.py")
controller = importlib.util.module_from_spec(spec)
spec.loader.exec_module(controller)
MANIFEST = Path(os.environ.get("DSH_TEST_MANIFEST", PRODUCT / "dsh_worker_sdk_manifest.json"))
if not MANIFEST.is_file():
    raise unittest.SkipTest("Set DSH_TEST_MANIFEST to the pinned manifest for an installed DSH fixture")
manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
socket.create_connection = socket.getaddrinfo = denied_network
socket.socket.connect = denied_network
wrapper_spec = importlib.util.spec_from_file_location("dsh_common_fixture", manifest["common_wrapper"]["path"])
common = importlib.util.module_from_spec(wrapper_spec)
wrapper_spec.loader.exec_module(common)


class Fixture:
    def __init__(self, root):
        self.root = root
        self.output = root / "controller"
        self.output.mkdir()
        self.assets = root / "assets"
        self.assets.mkdir()
        self.dsh_home = root / "private-dsh"
        self.hermes_home = root / "private-hermes"
        self.dsh_home.mkdir()
        self.hermes_home.mkdir()
        self.dsh_executable = self.assets / "dsh.cmd"
        self.dsh_executable.write_text("controlled fixture, never executed", encoding="utf-8")
        self.trace = []
        self.process = None
        self.launches = 0
        self.eof = threading.Event()
        self.waiting = threading.Event()
        self.allow_settle = threading.Event()
        self.mode = "normal"
        self.model = {"provider": "zai-coding-plan", "model": "glm-5.3", "reasoningEffort": "high", "preserved": "profile value"}
        self.profile = {"kind": "dsh", "provider_id": "glm-subscription", "model": "glm-5.3-flash", "reasoning_effort": "high",
                        "network_route": "direct", "billing": "subscription", "node_executable": str(Path(sys.executable)),
                        "dsh_executable": str(self.dsh_executable), "dsh_home": str(self.dsh_home), "hermes_home": str(self.hermes_home),
                        "project": "controlled-project", "working_directory": str(root), "output_directory": str(self.output),
                        "controller_script": str(PRODUCT / "external_dsh_worker.py"), "profile_manifest_sha256": "b" * 64}
        self.profile["controller_sha256"] = controller.digest(self.profile["controller_script"])
        for name in ["binding", "headless"]:
            source = PRODUCT / ("dsh_job_binding.mjs" if name == "binding" else "dsh_headless_worker.mjs")
            destination = self.assets / source.name
            shutil.copy2(source, destination)
            self.profile[name + "_script"] = str(destination)
            self.profile[name + "_sha256"] = controller.digest(destination)
        sdk = self.assets / "sdk.json"
        shutil.copy2(MANIFEST, sdk)
        self.profile["sdk_manifest"] = str(sdk)
        self.profile["sdk_manifest_sha256"] = controller.digest(sdk)
        job, lease = str(uuid.uuid4()), str(uuid.uuid4())
        self.value = {"schema_version": 1, "protocol_version": 1, "job_id": job, "lease_id": lease, "attempt": 1,
                      "capability": "c" * 64, "specification_sha256": "a" * 64, "catalog_sha256": "d" * 64,
                      "endpoint": f"http://127.0.0.1:8766/worker/{job}/{lease}/mcp", "timeout_ms": 5000, "max_steps": 10,
                      "deadline_epoch_ms": time.time_ns() // 1000000 + 5000, "controller": self.profile}
        self.path = root / "bootstrap.json"
        self.save()
        self.helper = types.SimpleNamespace(prepare=self.prepare, executable=lambda: str(self.dsh_executable), child_env=self.child_env,
                                            acquire_lock=self.acquire_lock, release_lock=self.release_lock)
        self.wrapper = types.SimpleNamespace(apply_overrides=common.apply_overrides, run_patch=common.run_patch,
                                             network_environment=common.network_environment, model_config=self.model_config)

    def save(self):
        self.path.write_text(json.dumps(self.value), encoding="utf-8")

    def prepare(self, project):
        self.trace.append("prepare")
        if project != "controlled-project":
            raise ValueError("Controlled project unavailable")
        return str(self.root)

    def child_env(self):
        return {"DSH_HOME": str(self.dsh_home), "APPDATA": os.environ["APPDATA"],
                "HTTP_PROXY": "http://controlled.invalid:1", "ALL_PROXY": "http://controlled.invalid:1"}

    def model_config(self, executable, env):
        self.trace.append("model-config")
        assert env["DSH_HOME"] == str(self.dsh_home)
        assert env["HERMES_HOME"] == str(self.hermes_home)
        assert env["NO_PROXY"] == "*"
        assert "HTTP_PROXY" not in env and "ALL_PROXY" not in env
        return self.model

    def acquire_lock(self):
        self.trace.append("lock")
        return self.hermes_home / "controlled-lock.json", {"pid": 123, "process_started": "fixture"}

    def release_lock(self, path, job):
        assert self.process is None or self.process.poll() is not None
        self.trace.append("release")

    def popen(self, command, **options):
        self.trace.append("launch")
        self.launches += 1
        assert command[0] == self.profile["node_executable"]
        assert command[-4:-2] == ["--profile", "headless"]
        assert self.value["capability"] not in json.dumps(command)
        assert options["shell"] is False and options["cwd"] == str(self.root)
        assert options["env"]["NO_PROXY"] == "*"
        fixture = self

        class Input:
            closed = False

            def close(self):
                if not self.closed:
                    fixture.trace.append("eof")
                    self.closed = True
                    fixture.eof.set()

            def write(self, value):
                raise AssertionError("Task data must not travel through child stdin")

        class Process:
            pid = 456
            returncode = None
            calls = 0
            stdin = Input()

            def wait(self, timeout=None):
                self.calls += 1
                if fixture.mode in {"timeout", "pending"} and self.calls == 1:
                    raise subprocess.TimeoutExpired("controlled child", timeout)
                if fixture.mode == "pending" and self.calls == 2:
                    raise subprocess.TimeoutExpired("controlled child", timeout)
                if fixture.mode == "pending":
                    fixture.waiting.set()
                    assert fixture.allow_settle.wait(2), "Controlled child was not settled"
                assert fixture.eof.wait(2), "Expected parent EOF or soft timeout"
                fixture.trace.append("ack")
                (fixture.output / "controller-result.json").write_text('{"finalize_acknowledged":true}', encoding="utf-8")
                self.returncode = 0
                fixture.trace.append("settled")
                return 0

            def poll(self):
                return self.returncode

        self.process = Process()
        return self.process

    def run(self, parent=None):
        with patch.dict(os.environ, {}, clear=False):
            return controller.run(self.path, wrapper=self.wrapper, helper=self.helper, popen=self.popen,
                                  parent_input=parent if parent is not None else io.BytesIO(b"discarded parent data"))


class ControllerTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="dsh-launcher-", dir=os.environ.get("DSH_TEST_OUTPUT"))
        self.addCleanup(self.temporary.cleanup)
        self.fixture = Fixture(Path(self.temporary.name))

    def test_actual_stdin_relay_uses_its_raw_reader_for_shutdown(self):
        source = sys.stdin.buffer
        with patch.object(controller.threading, "Thread") as thread:
            controller.ParentInputRelay(source, io.BytesIO())
        self.assertIs(thread.call_args.kwargs["args"][0], getattr(source, "raw", source))

    def test_library_buffered_input_keeps_its_reader_and_delivers_eof(self):
        source = io.BufferedReader(io.BytesIO(b"discarded library data"))
        destination = io.BytesIO()
        with patch.object(controller.threading, "Thread") as thread:
            controller.ParentInputRelay(source, destination)
        self.assertIs(thread.call_args.kwargs["args"][0], source)
        relay = controller.ParentInputRelay(source, destination)
        relay.start()
        relay.thread.join(timeout=2)
        self.assertFalse(relay.thread.is_alive())
        self.assertTrue(destination.closed)
        self.assertTrue(relay.closed)

    def test_exact_subscription_model_effort_direct_overlay_and_lock_lifecycle(self):
        f = self.fixture
        self.assertEqual(f.run(), 0)
        overlay = json.loads((f.output / "job.patch.json").read_text(encoding="utf-8"))
        model = next(row["config"] for row in overlay if row["id"] == "agent-default-model")
        self.assertEqual(model, {**f.model, "model": "glm-5.3-flash"})
        self.assertTrue(next(row for row in overlay if row.get("id") == "headless-runner")["disabled"])
        runner = next(row for patch in overlay for row in patch.get("insert", []) if row["id"] == "codepilot-job-runner")
        self.assertEqual(runner["config"], {"jobBootstrap": str(f.path), "json": True})
        self.assertNotIn(f.value["capability"], json.dumps(overlay))
        self.assertLess(f.trace.index("eof"), f.trace.index("ack"))
        self.assertLess(f.trace.index("settled"), f.trace.index("release"))
        receipt = json.loads((f.output / "receipt.json").read_text(encoding="utf-8"))
        self.assertEqual(receipt["billing"], "subscription")
        self.assertEqual(receipt["network_route"], "direct")

    def test_soft_timeout_closes_only_the_owned_stdin_and_waits(self):
        f = self.fixture
        f.mode = "timeout"
        self.assertEqual(f.run(), 0)
        self.assertEqual(f.process.calls, 2)
        self.assertEqual(f.trace.count("eof"), 1)
        self.assertEqual(f.trace[-1], "release")

    def test_lock_stays_owned_until_lingering_child_actually_settles(self):
        f = self.fixture
        f.mode = "pending"
        errors = []

        def execute():
            try:
                f.run()
            except subprocess.TimeoutExpired:
                errors.append("timeout")

        thread = threading.Thread(target=execute)
        thread.start()
        self.assertTrue(f.waiting.wait(2))
        self.assertNotIn("release", f.trace)
        f.allow_settle.set()
        thread.join(2)
        self.assertFalse(thread.is_alive())
        self.assertEqual(errors, ["timeout"])
        self.assertEqual(f.trace[-2:], ["settled", "release"])

    def test_changed_current_effort_is_rejected_before_lock_or_launch(self):
        f = self.fixture
        f.model["reasoningEffort"] = "max"
        with self.assertRaisesRegex(controller.ControllerFailure, "DSH_EFFORT_CHANGED"):
            f.run()
        self.assertNotIn("lock", f.trace)
        self.assertEqual(f.launches, 0)

    def test_updated_headless_profile_enables_managed_credentials_and_native_executor(self):
        model = {"provider": "zai-coding-plan", "model": "glm-5.3-flash"}
        assets = PRODUCT.resolve()
        overlay = controller.job_overlay(model, assets / "bootstrap.json", assets / "dsh_headless_worker.mjs",
                                         sdk_version="0.2.2-rc.1")
        rows = {row["id"]: row for row in overlay if "id" in row}
        self.assertEqual(rows["credentials"], {"id": "credentials", "disabled": False, "config": {"watch": False}})
        self.assertTrue(rows["tool-executor-ptc"]["disabled"])
        self.assertFalse(rows["tool-executor-native"]["disabled"])
        self.assertEqual(rows["tools"]["config"], {})

    def test_unknown_credential_fields_are_rejected_at_both_boundaries(self):
        f = self.fixture
        f.value["api_key_file"] = "forbidden"
        f.save()
        with self.assertRaisesRegex(controller.ControllerFailure, "INVALID_BOOTSTRAP"):
            controller.bootstrap(f.path, controller.__file__)
        del f.value["api_key_file"]
        f.profile["env"] = "forbidden"
        f.save()
        with self.assertRaisesRegex(controller.ControllerFailure, "INVALID_DSH_PROFILE"):
            controller.bootstrap(f.path, controller.__file__)

    def test_asset_tamper_and_nonloopback_facade_are_rejected(self):
        f = self.fixture
        Path(f.profile["binding_script"]).write_text("tampered", encoding="utf-8")
        with self.assertRaisesRegex(controller.ControllerFailure, "CONTROLLER_ASSET_CHANGED"):
            controller.bootstrap(f.path, controller.__file__)
        f.value["endpoint"] = "http://example.invalid:8766/worker"
        f.save()
        with self.assertRaisesRegex(controller.ControllerFailure, "INVALID_WORKER_ENDPOINT"):
            controller.bootstrap(f.path, controller.__file__)

    def test_manifest_and_sdk_imports_are_verified_without_profile_access(self):
        f = self.fixture
        materialized = controller.materialize(manifest, f.output / "isolated-runtime", f.profile["binding_script"], f.profile["headless_script"])
        imports = Path(materialized["runtime_directory"]) / "sdk-imports.mjs"
        self.assertEqual(controller.digest(imports), materialized["sdk_imports_sha256"])
        self.assertIn("file:///", imports.read_text(encoding="utf-8"))
        self.assertNotIn("credentials", imports.read_text(encoding="utf-8"))

    def test_protocol_boolean_version_is_rejected(self):
        f = self.fixture
        f.value["protocol_version"] = True
        f.save()
        with self.assertRaisesRegex(controller.ControllerFailure, "INVALID_BOOTSTRAP"):
            controller.bootstrap(f.path, controller.__file__)


if __name__ == "__main__":
    unittest.main()

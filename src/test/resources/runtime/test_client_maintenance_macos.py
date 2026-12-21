import contextlib
import copy
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import stat
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import mock_open, patch

SOURCE = Path(__file__).resolve().parents[3] / "main/resources/runtime/client-maintenance-macos.py"
spec = importlib.util.spec_from_file_location("runtime_maintenance", SOURCE)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class MaintenanceTest(unittest.TestCase):
    def setUp(self):
        self.installation = "bootstrap-existing"
        self.root = "/Library/AutoWonder/instances/" + hashlib.sha256(self.installation.encode()).hexdigest()[:12]
        self.instance = {"runtimeInstanceId": "21", "installationId": self.installation, "tenantId": "7", "workspaceId": "42"}
        self.record = {"config": {"installationId": self.installation, "stateRoot": self.root, "instanceRef": self.instance, "user": "awexisting"}, "uid": 309, "systemUnit": "com.autowonder.runtime." + self.installation, "desiredState": "RUNNING"}
        self.plan = {"runtimeInstanceId": "21", "installationId": self.installation, "action": "UPGRADE", "targetVersion": "0.4.2", "targetDigest": "b" * 64, "currentVersion": "0.4.1", "managerEpoch": "3", "managerOnline": False, "lifecycleState": "DEGRADED", "activeOperation": None}
        self.ready = dict(self.plan, currentVersion="0.4.2", managerEpoch="4", managerOnline=True, lifecycleState="READY", action="RECONNECT", targetVersion=None, targetDigest=None)
        self.requests = []
        self.argv = ["https://runtime.example", "21", self.installation, "UPGRADE", "0.4.2", "b" * 64]

    def run_main(self, replies, transport=0):
        queue = iter(replies)
        last = replies[-1]

        def private(path, owner, *args, **kwargs):
            if path.endswith("installation.json"):
                return copy.deepcopy(self.record)
            self.assertEqual(owner, 309)
            self.assertTrue(kwargs.get("private"))
            return {"endpoint": "https://runtime.example", "current": "fixture-machine-key"}

        def run(command, **kwargs):
            nonlocal last
            if command[0] == "/bin/launchctl":
                return SimpleNamespace(returncode=0)
            self.assertNotIn("fixture-machine-key", " ".join(command))
            config = kwargs["input"].decode()
            self.assertIn("Authorization: Bearer fixture-machine-key", config)
            self.assertIn("--max-redirs", command)
            path = json.loads(config.splitlines()[0].split(" = ", 1)[1]).split("/api/runtime-control/v1", 1)[1]
            payload = None
            for line in config.splitlines():
                if line.startswith("data = "):
                    payload = json.loads(json.loads(line[7:]))
            self.requests.append((path, payload))
            if payload is None:
                last = next(queue, last)
                response = last
            else:
                response = {"requestId": payload["requestId"]}
            return SimpleNamespace(returncode=transport, stdout=json.dumps(response).encode() + b"\n200", stderr=b"fixture-machine-key")

        service = {"Label": self.record["systemUnit"], "UserName": "awexisting", "ProgramArguments": [self.root + "/autowonder-shell", "--state-root", self.root + "/state"]}
        with contextlib.ExitStack() as stack:
            stack.enter_context(patch.object(module.os, "geteuid", return_value=0))
            stack.enter_context(patch.object(module.sys, "platform", "darwin"))
            stack.enter_context(patch.object(module, "private_json", side_effect=private))
            stack.enter_context(patch.object(module, "maintenance_lock", side_effect=lambda root: contextlib.nullcontext()))
            stack.enter_context(patch.object(module.os, "lstat", side_effect=lambda path: SimpleNamespace(st_mode=(stat.S_IFDIR | 0o750) if path == self.root else (stat.S_IFREG | 0o644), st_uid=0, st_nlink=1, st_size=200)))
            stack.enter_context(patch("builtins.open", mock_open(read_data=b"fixture")))
            stack.enter_context(patch.object(module.plistlib, "load", return_value=service))
            stack.enter_context(patch.object(module.subprocess, "run", side_effect=run))
            starter = stack.enter_context(patch.object(module.subprocess, "Popen", return_value=SimpleNamespace(poll=lambda: 0, returncode=0)))
            stack.enter_context(patch.object(module.time, "sleep"))
            out = stack.enter_context(contextlib.redirect_stdout(io.StringIO()))
            result = module.main(self.argv)
            self.assertNotIn("fixture-machine-key", out.getvalue())
            return result, starter.call_args_list, out.getvalue()

    def test_upgrade_uses_original_identity_pins_target_and_waits_for_fresh_ack(self):
        before = copy.deepcopy(self.record)
        result, starts, output = self.run_main([self.plan, self.ready])
        self.assertEqual(result, 0)
        posted = [(path, body) for path, body in self.requests if body]
        self.assertEqual(len(posted), 1)
        self.assertEqual(posted[0][0], "/client-maintenance/upgrade")
        self.assertEqual(posted[0][1]["targetDigest"], "b" * 64)
        self.assertTrue(any("?requestId=" in path for path, _ in self.requests))
        self.assertEqual(starts[0].args[0], ["/bin/launchctl", "kickstart", "-k", "system/" + self.record["systemUnit"]])
        self.assertEqual(self.record, before)
        self.assertIn("connected successfully", output)
        self.assertFalse(any("register" in path or "enroll" in path for path, _ in self.requests))

    def test_reconnect_does_not_create_an_upgrade(self):
        self.argv[3:] = ["RECONNECT", "", ""]
        self.assertEqual(self.run_main([self.plan, self.ready])[0], 0)
        self.assertFalse(any(body for _, body in self.requests))

    def test_stale_target_or_foreign_instance_never_restarts_a_service(self):
        for changed in (dict(self.plan, targetDigest="c" * 64), dict(self.plan, installationId="foreign")):
            with self.assertRaises(module.MaintenanceError):
                self.run_main([changed])
            self.assertFalse(any(body for _, body in self.requests))

    def test_stop_is_preserved_and_only_reconnection_is_requested(self):
        plan = dict(self.plan, activeOperation={"requestId": "stop-original", "operationType": "STOP", "phase": "WAITING_FOR_IDLE"})
        result, starts, output = self.run_main([plan])
        self.assertEqual(result, 2)
        self.assertEqual(len(starts), 1)
        self.assertIn("Existing STOP operation was preserved", output)
        self.assertFalse(any(body for _, body in self.requests))

    def test_active_upgrade_is_resumed_without_duplicate_submission_and_failure_is_not_success(self):
        plan = dict(self.plan, activeOperation={"requestId": "original", "operationType": "UPGRADE", "phase": "STAGING"})
        failed = dict(self.plan, observedOperation={"requestId": "original", "phase": "FAILED"})
        with self.assertRaisesRegex(module.MaintenanceError, "did not complete"):
            self.run_main([plan, failed])
        self.assertFalse(any(body for _, body in self.requests))

    def test_local_stop_is_not_undone_and_transport_errors_do_not_expose_credentials(self):
        self.record["desiredState"] = "STOPPED"
        with self.assertRaisesRegex(module.MaintenanceError, "local stop is pending"):
            self.run_main([self.plan])
        self.assertEqual(self.requests, [])
        self.record["desiredState"] = "RUNNING"
        with self.assertRaises(module.MaintenanceError) as error:
            self.run_main([self.plan], transport=7)
        self.assertNotIn("fixture-machine-key", str(error.exception))

    def test_old_ready_observation_is_not_treated_as_reconnection(self):
        self.argv[3:] = ["RECONNECT", "", ""]
        stale = dict(self.ready, managerEpoch="3")
        with patch.object(module.time, "monotonic", side_effect=[0, 1, 2, 100]):
            result, _, output = self.run_main([self.plan, stale])
        self.assertEqual(result, 2)
        self.assertNotIn("connected successfully", output)

    def test_same_installation_maintenance_commands_are_serialized(self):
        with tempfile.TemporaryDirectory() as directory:
            root = str(Path(directory).resolve())
            with module.maintenance_lock(root):
                with self.assertRaisesRegex(module.MaintenanceError, "Another maintenance command"):
                    with module.maintenance_lock(root):
                        self.fail("second maintenance entered")
            with module.maintenance_lock(root):
                pass

    def test_real_private_files_reject_symlinks_links_permissions_and_wrong_owners(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory).resolve() / "credential.json"
            path.write_text('{"value":"fixture"}')
            path.chmod(0o600)
            self.assertEqual(module.private_json(str(path), os.getuid(), private=True), {"value": "fixture"})
            path.chmod(0o644)
            with self.assertRaises(module.MaintenanceError):
                module.private_json(str(path), os.getuid(), private=True)
            path.chmod(0o600)
            with self.assertRaises(module.MaintenanceError):
                module.private_json(str(path), os.getuid() + 1, private=True)
            link = Path(directory).resolve() / "link.json"
            link.symlink_to(path)
            with self.assertRaises(module.MaintenanceError):
                module.private_json(str(link), os.getuid(), private=True)
            link.unlink()
            os.link(path, link)
            with self.assertRaises(module.MaintenanceError):
                module.private_json(str(path), os.getuid(), private=True)


if __name__ == "__main__":
    unittest.main()

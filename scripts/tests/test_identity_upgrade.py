"""Exercise the shipped shell entry points without contacting a Docker daemon."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


class IdentityUpgradeTest(unittest.TestCase):
    def run_upgrade(self, *args, result="BLOCK", local=False):
        with tempfile.TemporaryDirectory() as directory:
            tmp = Path(directory)
            docker = tmp / "docker"
            trace = tmp / "trace"
            docker.write_text("""#!/bin/sh
echo "$*" >> "$TRACE"
case "$*" in
  *" run "*)
    case "$RESULT" in
      PASS) echo IDENTITY_PREFLIGHT=PASS ;;
      MIXED) echo 'IDENTITY_BLOCK code=CHECK_FAILED'; echo IDENTITY_PREFLIGHT=PASS ;;
      TWICE) echo IDENTITY_PREFLIGHT=PASS; echo IDENTITY_PREFLIGHT=PASS ;;
      EMPTY) exit 0 ;;
      SPOOF) echo IDENTITY_PREFLIGHT=PASS; exit 1 ;;
      *) echo 'IDENTITY_BLOCK code=HTTPS_REQUIRED connection=42 field=TOKEN'
         echo 'sensitive-untrusted-value' >&2
         echo 'IDENTITY_PREFLIGHT=BLOCKED'; exit 2 ;;
    esac ;;
  *" exec "*)
    sql=$(cat)
    case "$sql" in
      *server_uuid*) echo 'server/autowonder' ;;
      *'SELECT 1'*) echo 1 ;;
      *) echo UNEXPECTED_DATABASE_OPERATION >> "$TRACE"; exit 5 ;;
    esac ;;
esac
""")
            docker.chmod(0o700)
            env = dict(PATH=directory + ":" + os.environ["PATH"], TRACE=str(trace), RESULT=result)
            if local:
                env["AUTOWONDER_DEPLOYMENT"] = "local-s3"
            p = subprocess.run(["sh", "docs/community/upgrade-db.sh", *args],
                               cwd=ROOT, env=env, text=True, capture_output=True)
            calls = trace.read_text() if trace.exists() else ""
            self.assertNotIn(" stop ", calls)
            self.assertNotIn("UNEXPECTED_DATABASE_OPERATION", calls)
            self.assertNotIn("sensitive-untrusted-value", p.stdout + p.stderr)
            return p, calls

    def test_blocks_before_baseline_writes_and_stop(self):
        for args in ((), ("--baseline", "1.4.1"), ("--allow-destructive",)):
            p, calls = self.run_upgrade(*args)
            self.assertNotEqual(p.returncode, 0)
            if "--baseline" in args:
                self.assertNotIn(" up ", calls)
            self.assertIn("IdentityUpgradeCheck", calls)
            self.assertIn("HTTPS_REQUIRED connection=42 field=TOKEN", p.stdout + p.stderr)

    def test_preflight_only_requires_success_marker_and_exit_status(self):
        for mode in ("PASS", "EMPTY", "SPOOF", "BLOCK", "TWICE", "MIXED"):
            p, calls = self.run_upgrade("--check-login", result=mode, local=True)
            self.assertEqual(p.returncode == 0, mode == "PASS", p.stderr)
            self.assertIn("docker-compose.local-s3.yml", calls)
            self.assertIn("server/autowonder", calls)
            self.assertNotIn(" up ", calls)

    def test_check_never_restores_or_stamps_history(self):
        for flag in ("--restore", "--baseline"):
            p, calls = self.run_upgrade("--check-login", flag, "VERSION")
            self.assertNotEqual(p.returncode, 0)
            self.assertEqual(calls, "")

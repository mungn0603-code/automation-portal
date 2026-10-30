"""CI isolation, secret redaction and timeout diagnostics without Docker."""
import contextlib
import importlib.util
import io
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location(
    "flyway_ci", Path(__file__).with_name("flyway_backup_restore.py"))
ci = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ci)


class CiTests(unittest.TestCase):
    def test_ci_does_not_query_development_compose_or_inspect(self):
        with patch.object(ci.pg, "command") as command, patch.object(ci.pg, "inspect_container") as inspect:
            self.assertIsNone(ci.development_state(True))
        command.assert_not_called()
        inspect.assert_not_called()

    def test_inherited_database_and_compose_settings_are_removed(self):
        poisoned = {"POSTGRES_DATA_DIR": "/never-use", "POSTGRES_PASSWORD": "unused",
                    "SPRING_DATASOURCE_URL": "unused", "PGPASSWORD": "unused",
                    "COMPOSE_FILE": "/missing.yaml", "COMPOSE_ENV_FILES": "/missing.env",
                    "PATH": "/bin"}
        with patch.dict(os.environ, poisoned, clear=True):
            env = ci.clean_env()
        self.assertEqual(env, {"PATH": "/bin", "COMPOSE_DISABLE_ENV_FILE": "1"})

    def test_failure_diagnostics_redact_all_registered_passwords(self):
        secret = secrets.token_hex(16)
        result = subprocess.CompletedProcess([], 1, secret.encode(), secret.encode())
        output = io.StringIO()
        with patch.object(ci.pg, "PRIVATE_VALUES", [secret]), \
                patch.object(ci.subprocess, "run", return_value=result) as run, \
                contextlib.redirect_stderr(output):
            ci.diagnostics(["docker", "compose", "-p", "isolated-test"], {}, "test")
        self.assertNotIn(secret, output.getvalue())
        self.assertIn("[REDACTED]", output.getvalue())
        self.assertEqual(run.call_count, 2)
        for call in run.call_args_list:
            self.assertNotIn("config", call.args[0])
            self.assertNotIn("inspect", call.args[0])

    def test_boot_timeout_preserves_redacted_log_and_stops_exact_test_app(self):
        secret = secrets.token_hex(16)
        timeout = subprocess.TimeoutExpired(["docker"], 900, output=secret.encode(), stderr=b"timeout")
        stopped = subprocess.CompletedProcess([], 0, b"", b"")
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            (work / "gradle-cache-path.txt").write_text(str(work), encoding="utf-8")
            with patch.object(ci.pg, "PRIVATE_VALUES", [secret]), \
                    patch.object(ci.pg, "command", side_effect=[b"container", b'{"test-network":{}}']), \
                    patch.object(ci.subprocess, "run", side_effect=[timeout, stopped]) as run:
                with self.assertRaisesRegex(RuntimeError, "timed out"):
                    ci.boot(["docker", "compose"], {}, work, "migrate", "test_db", "test_user", secret)
            log = (work / "migrate.log").read_text(encoding="utf-8")
            self.assertNotIn(secret, log)
            self.assertIn("[REDACTED]", log)
            stop = run.call_args_list[-1].args[0]
            self.assertEqual(stop[:4], ["docker", "stop", "--time", "10"])
            self.assertTrue(stop[4].startswith("ax-flyway-app-"))

    @unittest.skipUnless(os.name == "posix", "CI runner uses Linux")
    def test_ci_rejects_repository_storage_before_creating_files(self):
        with patch.object(sys, "argv", ["test", "--ci", "--test-root", str(ci.ROOT / "infra/runtime")]), \
                patch.object(ci.pg, "storage_dir") as storage:
            with self.assertRaisesRegex(RuntimeError, "outside the repository"):
                ci.main()
        storage.assert_not_called()


if __name__ == "__main__":
    unittest.main()

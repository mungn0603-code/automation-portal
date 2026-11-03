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
    def manifest_fixture(self, directory, versions=('1','2')):
        directory.mkdir(parents=True,exist_ok=True)
        for version in versions:
            (directory / f'V{version}__example.sql').write_text('SELECT ' + version + ';\n',encoding='utf-8')
        return ci.migration_manifest(directory)

    def history_fixture(self, expected):
        return [dict(installed_rank=i,version=row['version'],type='SQL',script=row['script'],
                     checksum=row['checksum'],success=True) for i,row in enumerate(expected,1)]

    def test_manifest_sorts_future_versions_and_requires_every_source_row(self):
        with tempfile.TemporaryDirectory() as folder:
            expected=self.manifest_fixture(Path(folder),('10','2','1'))
            self.assertEqual([row['version'] for row in expected],['1','2','10'])
            rows=self.history_fixture(expected)
            self.assertEqual(ci.validate_history(rows,expected),rows)
            for wrong in (rows[:-1],rows+[rows[-1]],[],list(reversed(rows))):
                with self.assertRaises(RuntimeError): ci.validate_history(wrong,expected)

    def test_history_rejects_failures_wrong_checksum_script_type_version_and_rank(self):
        with tempfile.TemporaryDirectory() as folder:
            expected=self.manifest_fixture(Path(folder))
            for key,value in [('success',False),('success','true'),('checksum',0),('script','unknown.sql'),
                              ('type','BASELINE'),('version','3'),('installed_rank',9)]:
                with self.subTest(key=key,value=value):
                    rows=self.history_fixture(expected)
                    rows[1][key]=value
                    with self.assertRaises(RuntimeError): ci.validate_history(rows,expected)

    def test_manifest_crc_matches_real_v1_and_ignores_bom_line_endings(self):
        current=ci.migration_manifest(ci.ROOT/'apps/api/src/main/resources/db/migration')
        self.assertEqual(current[0]['checksum'],1395713713)
        with tempfile.TemporaryDirectory() as folder:
            path=Path(folder)/'V1__unicode.sql'
            path.write_bytes('SELECT 1;\n-- 한글\n'.encode('utf-8'))
            first=ci.migration_manifest(Path(folder))[0]['checksum']
            path.write_bytes(b'\xef\xbb\xbf'+'SELECT 1;\r\n-- 한글\r\n'.encode('utf-8'))
            self.assertEqual(ci.migration_manifest(Path(folder))[0]['checksum'],first)
            path.write_text('SELECT 2;',encoding='utf-8')
            self.assertNotEqual(ci.migration_manifest(Path(folder))[0]['checksum'],first)

    def test_manifest_rejects_missing_v1_duplicate_versions_and_unsupported_sql(self):
        for versions in ((),('2',),('1','1_0')):
            with self.subTest(versions=versions),tempfile.TemporaryDirectory() as folder:
                with self.assertRaises(RuntimeError): self.manifest_fixture(Path(folder),versions)
        with tempfile.TemporaryDirectory() as folder:
            self.manifest_fixture(Path(folder),('1',))
            (Path(folder)/'R__repeat.sql').write_text('SELECT 1;',encoding='utf-8')
            with self.assertRaisesRegex(RuntimeError,'Unsupported'): ci.migration_manifest(Path(folder))

    def test_fixture_keeps_all_business_tables_and_checks_seed_payload(self):
        counts={table:2 if table=='task_action_logs' else 1 for table in ci.TABLES}
        self.assertEqual(len(counts),15)
        ci.validate_fixture(dict(counts=counts,seed_records=[]))
        counts=dict(counts,seed_records=3)
        seed=[dict(table_name=t,row_id=1) for t in ('courses','tasks','users')]
        ci.validate_fixture(dict(counts=counts,seed_records=seed))
        with self.assertRaises(RuntimeError): ci.validate_fixture(dict(counts=counts,seed_records=[]))
        wrong=[dict(row) for row in seed]; wrong[0]['row_id']=2
        with self.assertRaises(RuntimeError): ci.validate_fixture(dict(counts=counts,seed_records=wrong))
        counts.pop('audit_logs')
        with self.assertRaises(RuntimeError): ci.validate_fixture(dict(counts=counts,seed_records=seed))

    def test_snapshot_refuses_missing_seed_records_when_v2_is_present(self):
        with tempfile.TemporaryDirectory() as folder:
            work=Path(folder)
            expected=self.manifest_fixture(work/'api/src/main/resources/db/migration')
            rows=self.history_fixture(expected)
            with patch.object(ci,'query',side_effect=[ci.json.dumps(rows),'f']):
                with self.assertRaisesRegex(RuntimeError,'seed_records presence'):
                    ci.snapshot([],{},work)

    def test_v2_constraint_probe_is_opt_in_by_manifest_and_failures_propagate(self):
        with tempfile.TemporaryDirectory() as folder:
            work=Path(folder)
            with patch.object(ci,'sql') as sql:
                ci.verify_v2_constraints([],{},work,[dict(version='1')])
            sql.assert_not_called()
            with patch.object(ci,'sql',side_effect=RuntimeError('constraint rejected')):
                with self.assertRaisesRegex(RuntimeError,'constraint rejected'):
                    ci.verify_v2_constraints([],{},work,[dict(version='1'),dict(version='2')])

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

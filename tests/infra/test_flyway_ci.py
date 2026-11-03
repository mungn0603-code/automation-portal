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

    def test_gradle_build_is_opt_in(self):
        with patch.object(sys, 'argv', ['test', '--ci']):
            self.assertFalse(ci.parse_args().gradle_build)
        with patch.object(sys, 'argv', ['test', '--ci', '--gradle-build']):
            self.assertTrue(ci.parse_args().gradle_build)

    def build_fixture(self, work, *, tests=12, failures=0, errors=0, skipped=0, secret=''):
        (work / 'gradle-cache-path.txt').write_text(str(work / 'cache'), encoding='utf-8')
        results = work / 'api/build/test-results/test'
        results.mkdir(parents=True)
        (results / 'TEST-example.xml').write_text(
            f'<testsuite tests="{tests}" failures="{failures}" errors="{errors}" skipped="{skipped}">'
            f'<system-out>{secret}</system-out></testsuite>', encoding='utf-8')
        html = work / 'api/build/reports/tests/test'
        html.mkdir(parents=True)
        (html / 'index.html').write_text('<html>' + secret + '</html>', encoding='utf-8')
        (html / 'unexpected.env').write_text(secret, encoding='utf-8')
        (results / 'binary').mkdir()
        (results / 'binary/output.bin').write_bytes(secret.encode())
        libs = work / 'api/build/libs'
        libs.mkdir()
        (libs / 'portal.jar').write_bytes(b'test artifact')

    def test_build_uses_isolated_db_and_full_build_without_skip_flags(self):
        secret = secrets.token_hex(32)
        poisoned = {'SPRING_DATASOURCE_URL':'jdbc:postgresql://development',
                    'POSTGRES_PASSWORD':'development', 'PGPASSWORD':'development',
                    'COMPOSE_FILE':'development', 'GRADLE_OPTS':'do-not-use',
                    'JAVA_TOOL_OPTIONS':'do-not-use', 'AUTH_MODE':'disabled',
                    'TEST_LOGIN_PASSWORD':'developer-only', 'PORTAL_AUTH_MODE':'disabled', 'PATH':'/bin'}
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            self.build_fixture(work, secret=secret)
            ok = subprocess.CompletedProcess([], 0, secret.encode(), b'')
            with patch.object(ci.pg, 'PRIVATE_VALUES', [secret]), \
                    patch.object(ci.pg, 'command', side_effect=[b'db-id', b'{"isolated-network":{}}']), \
                    patch.object(ci.subprocess, 'run', return_value=ok) as run:
                summary = ci.gradle_build(['docker','compose','-p','isolated'], poisoned,
                                          work,'test_db','test_user',secret)
            command = run.call_args_list[0].args[0]
            self.assertEqual(command[-7:], ['eclipse-temurin:21-jdk','bash','./gradlew',
                                           '--no-daemon','--console=plain','--stacktrace','build'])
            self.assertEqual(command[command.index('--network')+1], 'isolated-network')
            self.assertNotIn(secret, repr(command))
            env = run.call_args_list[0].kwargs['env']
            self.assertEqual(env['SPRING_DATASOURCE_URL'],'jdbc:postgresql://db:5432/test_db')
            self.assertEqual(env['SPRING_DATASOURCE_USERNAME'],'test_user')
            self.assertEqual(env['SPRING_DATASOURCE_PASSWORD'],secret)
            self.assertEqual(env['GRADLE_USER_HOME'],'/cache')
            self.assertEqual(env['AUTH_MODE'],'test')
            self.assertEqual(env['SESSION_COOKIE_SECURE'],'false')
            self.assertEqual(env['AUTH_ALLOWED_ORIGINS'],'http://localhost:5173,http://localhost:8080')
            self.assertEqual(len(env['TEST_LOGIN_PASSWORD']),64)
            self.assertNotEqual(env['TEST_LOGIN_PASSWORD'],'developer-only')
            self.assertNotIn('PORTAL_AUTH_MODE',env)
            self.assertNotIn(env['TEST_LOGIN_PASSWORD'],repr(command))
            for key in ('POSTGRES_PASSWORD','PGPASSWORD','COMPOSE_FILE','GRADLE_OPTS','JAVA_TOOL_OPTIONS'):
                self.assertNotIn(key, env)
            self.assertEqual(summary, dict(tests=12, failures=0, errors=0, skipped=0))
            reports = work / 'reports'
            self.assertTrue((reports / 'html/index.html').is_file())
            self.assertTrue((reports / 'junit/TEST-example.xml').is_file())
            for path in reports.rglob('*'):
                if path.is_file():
                    self.assertNotIn(secret, path.read_text())
                    self.assertNotIn(path.suffix, ('.env','.bin','.jar'))

    def test_build_failure_propagates_and_keeps_sanitized_reports(self):
        secret = secrets.token_hex(32)
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            self.build_fixture(work, failures=1, secret=secret)
            failed = subprocess.CompletedProcess([], 1, b'JUnit failed: ', secret.encode())
            stopped = subprocess.CompletedProcess([], 0, b'', b'')
            with patch.object(ci.pg, 'PRIVATE_VALUES', [secret]), \
                    patch.object(ci.pg, 'command', side_effect=[b'db-id', b'{"test-network":{}}']), \
                    patch.object(ci.subprocess, 'run', side_effect=[failed,stopped]):
                with self.assertRaisesRegex(RuntimeError, 'Gradle build failed') as caught:
                    ci.gradle_build(['docker','compose'], {},work,'test_db','test_user',secret)
            self.assertNotIn(secret, str(caught.exception))
            self.assertNotIn(secret, (work / 'reports/gradle-build.log').read_text())
            self.assertTrue((work / 'reports/junit/TEST-example.xml').is_file())

    def test_build_timeout_redacts_log_collects_reports_and_stops_exact_container(self):
        secret = secrets.token_hex(32)
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            self.build_fixture(work, secret=secret)
            timeout = subprocess.TimeoutExpired(['docker'],900,output=secret.encode(),stderr=b'timeout')
            stopped = subprocess.CompletedProcess([],0,b'',b'')
            with patch.object(ci.pg,'PRIVATE_VALUES',[secret]), \
                    patch.object(ci.pg,'command',side_effect=[b'db-id',b'{"test-network":{}}']), \
                    patch.object(ci.subprocess,'run',side_effect=[timeout,stopped]) as run:
                with self.assertRaisesRegex(RuntimeError,'timed out'):
                    ci.gradle_build(['docker','compose'],{},work,'test_db','test_user',secret)
            stop = run.call_args_list[-1].args[0]
            self.assertEqual(stop[:4], ['docker','stop','--time','10'])
            self.assertEqual(stop[4], 'ax-flyway-app-' + work.name[:12] + '-gradle-build')
            self.assertNotIn(secret,(work / 'reports/gradle-build.log').read_text())
            self.assertTrue((work / 'reports/html/index.html').is_file())

    def test_success_exit_cannot_hide_failed_skipped_or_missing_tests(self):
        for counts in (dict(tests=0),dict(failures=1),dict(errors=1),dict(skipped=1)):
            with self.subTest(counts=counts), tempfile.TemporaryDirectory() as folder:
                work = Path(folder)
                self.build_fixture(work, **counts)
                ok = subprocess.CompletedProcess([],0,b'',b'')
                with patch.object(ci.pg,'command',side_effect=[b'db-id',b'{"network":{}}']), \
                        patch.object(ci.subprocess,'run',return_value=ok):
                    with self.assertRaisesRegex(RuntimeError,'JUnit must execute'):
                        ci.gradle_build(['docker','compose'],{},work,'db','user','unused')

    def test_build_failure_happens_before_fixture_insertion(self):
        with tempfile.TemporaryDirectory() as folder:
            args = ci.argparse.Namespace(ci=True,gradle_build=True,test_root=Path(folder),gradle_cache=None)
            with patch.object(ci,'parse_args',return_value=args), \
                    patch.object(ci.os,'name','posix'), \
                    patch.object(ci.shutil,'copytree'), patch.object(ci,'boot') as boot, \
                    patch.object(ci,'migration_history',return_value=([],[])), \
                    patch.object(ci,'snapshot',return_value={'counts':{}}), \
                    patch.object(ci,'gradle_build',side_effect=RuntimeError('build rejected')), \
                    patch.object(ci,'sql') as insert, patch.object(ci,'diagnostics'), \
                    patch.object(ci.pg,'command'):
                with self.assertRaisesRegex(RuntimeError,'build rejected'):
                    ci.main()
            boot.assert_called_once()
            insert.assert_not_called()

    def test_default_flow_reaches_fixture_without_running_build(self):
        with tempfile.TemporaryDirectory() as folder:
            args = ci.argparse.Namespace(ci=True,gradle_build=False,test_root=Path(folder),gradle_cache=None)
            with patch.object(ci,'parse_args',return_value=args), \
                    patch.object(ci.os,'name','posix'), patch.object(ci.shutil,'copytree'), \
                    patch.object(ci,'boot'), patch.object(ci,'migration_history',return_value=([],[])), \
                    patch.object(ci,'gradle_build') as build, \
                    patch.object(ci,'sql',side_effect=RuntimeError('fixture boundary')) as insert, \
                    patch.object(ci,'diagnostics'), patch.object(ci.pg,'command'):
                with self.assertRaisesRegex(RuntimeError,'fixture boundary'):
                    ci.main()
            build.assert_not_called()
            insert.assert_called_once()

    def test_report_redacts_html_json_and_refuses_symlink(self):
        secret = "private'quoted" + secrets.token_hex(16)
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            self.build_fixture(work)
            report = work / 'api/build/reports/tests/test/index.html'
            report.write_text(ci.html.escape(secret) + ' ' + ci.json.dumps(secret), encoding='utf-8')
            with patch.object(ci.pg,'PRIVATE_VALUES',[secret]):
                ci.collect_gradle_reports(work)
            clean = (work / 'reports/html/index.html').read_text()
            self.assertNotIn(secret,clean)
            self.assertNotIn(ci.html.escape(secret),clean)

    @unittest.skipUnless(os.name == 'posix', 'Report symlinks are tested on Linux')
    def test_report_symlink_cannot_publish_another_file(self):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            self.build_fixture(work)
            private = work / 'private.xml'
            private.write_text('<testsuite tests="1"/>', encoding='utf-8')
            (work / 'api/build/test-results/test/TEST-link.xml').symlink_to(private)
            with self.assertRaisesRegex(RuntimeError,'outside'):
                ci.collect_gradle_reports(work)

    def test_build_timeout_is_not_hidden_by_cleanup_timeout(self):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            self.build_fixture(work)
            build_timeout = subprocess.TimeoutExpired(['docker'], 900, output=b'build timeout')
            stop_timeout = subprocess.TimeoutExpired(['docker', 'stop'], 45)
            with patch.object(ci.pg, 'command', side_effect=[b'db', b'{"isolated":{}}']), \
                    patch.object(ci.subprocess, 'run', side_effect=[build_timeout, stop_timeout]), \
                    patch.object(ci.sys, 'stderr', new_callable=io.StringIO) as stderr:
                with self.assertRaisesRegex(RuntimeError, 'Gradle build timed out after 900 seconds'):
                    ci.gradle_build(['docker','compose'], {}, work, 'db', 'user', 'unused')
            self.assertIn('JAVA_CLEANUP_ERROR', stderr.getvalue())
            self.assertTrue((work / 'reports/junit/TEST-example.xml').is_file())

    def test_boot_timeout_is_not_hidden_by_cleanup_timeout(self):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            (work / 'gradle-cache-path.txt').write_text(str(work / 'cache'), encoding='utf-8')
            with patch.object(ci.pg, 'command', side_effect=[b'db', b'{"isolated":{}}']), \
                    patch.object(ci.subprocess, 'run', side_effect=[
                        subprocess.TimeoutExpired(['docker'],900,output=b'boot timeout'),
                        subprocess.TimeoutExpired(['docker','stop'],45)]), \
                    patch.object(ci.sys, 'stderr', new_callable=io.StringIO) as stderr:
                with self.assertRaisesRegex(RuntimeError, 'migrate timed out after 900 seconds'):
                    ci.boot(['docker','compose'], {}, work, 'migrate', 'db', 'user', 'unused')
            self.assertIn('JAVA_CLEANUP_ERROR', stderr.getvalue())
            self.assertTrue((work / 'migrate.log').is_file())

    def test_cleanup_failure_after_successful_build_still_fails(self):
        with tempfile.TemporaryDirectory() as folder:
            work = Path(folder)
            self.build_fixture(work)
            with patch.object(ci.pg, 'command', side_effect=[b'db', b'{"isolated":{}}']), \
                    patch.object(ci.subprocess, 'run', side_effect=[
                        subprocess.CompletedProcess([],0,b'',b''),
                        subprocess.TimeoutExpired(['docker','stop'],45)]), \
                    patch.object(ci.sys, 'stderr', new_callable=io.StringIO):
                with self.assertRaisesRegex(RuntimeError, 'JAVA_CLEANUP_ERROR'):
                    ci.gradle_build(['docker','compose'], {}, work, 'db', 'user', 'unused')
            self.assertTrue((work / 'reports/html/index.html').is_file())
            self.assertFalse((work / 'reports/gradle-build.json').exists())

    def test_generated_auth_password_is_redacted_from_failure_log_and_reports(self):
        auth_password=secrets.token_hex(32)
        database_password=secrets.token_hex(32)
        with tempfile.TemporaryDirectory() as folder:
            work=Path(folder)
            self.build_fixture(work,secret=auth_password)
            failed=subprocess.CompletedProcess([],1,auth_password.encode(),database_password.encode())
            stopped=subprocess.CompletedProcess([],0,b'',b'')
            with patch.object(ci.pg,'PRIVATE_VALUES',[database_password]), \
                    patch.object(ci.secrets,'token_hex',return_value=auth_password), \
                    patch.object(ci.pg,'command',side_effect=[b'db',b'{"isolated":{}}']), \
                    patch.object(ci.subprocess,'run',side_effect=[failed,stopped]):
                with self.assertRaisesRegex(RuntimeError,'Gradle build failed') as caught:
                    ci.gradle_build(['docker','compose'],{},work,'db','user',database_password)
            self.assertNotIn(auth_password,str(caught.exception))
            self.assertNotIn(database_password,str(caught.exception))
            for path in (work/'reports').rglob('*'):
                if path.is_file():
                    text=path.read_text()
                    self.assertNotIn(auth_password,text)
                    self.assertNotIn(database_password,text)

    def test_ci_does_not_query_development_compose_or_inspect(self):
        with patch.object(ci.pg, "command") as command, patch.object(ci.pg, "inspect_container") as inspect:
            self.assertIsNone(ci.development_state(True))
        command.assert_not_called()
        inspect.assert_not_called()

    def test_inherited_database_and_compose_settings_are_removed(self):
        poisoned = {"POSTGRES_DATA_DIR": "/never-use", "POSTGRES_PASSWORD": "unused",
                    "SPRING_DATASOURCE_URL": "unused", "PGPASSWORD": "unused",
                    "COMPOSE_FILE": "/missing.yaml", "COMPOSE_ENV_FILES": "/missing.env",
                    "AUTH_MODE": "disabled", "TEST_LOGIN_PASSWORD": "developer-only",
                    "AUTH_ALLOWED_ORIGINS": "https://developer.invalid", "SESSION_COOKIE_SECURE": "true",
                    "PORTAL_AUTH_MODE": "disabled", "SERVER_SERVLET_SESSION_COOKIE_SECURE": "true",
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

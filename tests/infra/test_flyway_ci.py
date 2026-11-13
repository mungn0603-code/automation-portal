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
import traceback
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
            with patch.object(ci,'finish_ci'), patch.object(ci,'ResourceLedger'), patch.object(ci,'parse_args',return_value=args), \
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
            with patch.object(ci,'finish_ci'), patch.object(ci,'ResourceLedger'), patch.object(ci,'parse_args',return_value=args), \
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
                        subprocess.TimeoutExpired(['docker','stop'],45)]) as run, \
                    patch.object(ci.sys, 'stderr', new_callable=io.StringIO) as stderr:
                with self.assertRaisesRegex(RuntimeError, 'migrate timed out after 900 seconds'):
                    ci.boot(['docker','compose'], {}, work, 'migrate', 'db', 'user', 'unused')
            self.assertEqual(run.call_args_list[0].args[0][-2:], [
                'bootRun', '--args=--spring.main.web-application-type=none '
                '--portal.nlp.retention-cleanup.enabled=false'])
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




class OwnershipTests(unittest.TestCase):
    def make_owner(self, folder):
        work = Path(folder) / ('a' * 32)
        work.mkdir()
        (work / 'data').mkdir()
        owner = ci.ResourceLedger(work, create=True)
        project = 'ax-flyway-' + work.name[:12]
        compose = ['docker', 'compose', '-p', project]
        with patch.object(ci.pg, 'command', return_value=b''):
            owner.register_project(compose=compose, env={'POSTGRES_PASSWORD': 'never-persist'}, data_dir=work / 'data')
        return owner, project

    def model(self, owner, project):
        cid, nid = 'b' * 64, 'c' * 64
        labels = {ci.RUN_LABEL: owner.work.name, ci.PROJECT_LABEL: project}
        container = dict(Id=cid, Name='/' + project + '-db-1',
                         Config={'Labels': dict(labels, **{'com.docker.compose.service': 'db'})},
                         Mounts=[dict(Type='bind', Source=str(owner.work / 'data'), Destination='/var/lib/postgresql/data')],
                         NetworkSettings={'Networks': {project + '_default': {'NetworkID': nid}}},
                         HostConfig={'PortBindings': {}, 'Privileged': False})
        network = dict(Id=nid, Name=project + '_default', Driver='bridge', Scope='local',
                       Labels=dict(labels, **{'com.docker.compose.network': 'default'}), Containers={cid: {}})
        containers, networks, mutations = {cid: container}, {nid: network}, []
        def command(args, **kwargs):
            if args[:2] == ['docker', 'ps']:
                return ('\n'.join(containers)).encode()
            if args[:3] == ['docker', 'network', 'ls']:
                return ('\n'.join(networks)).encode()
            if args[:2] == ['docker', 'inspect']:
                return ci.json.dumps([containers[args[-1]]]).encode()
            if args[:3] == ['docker', 'network', 'inspect']:
                return ci.json.dumps([networks[args[-1]]]).encode()
            if args[:3] == ['docker', 'rm', '-f']:
                mutations.append(args);containers.pop(args[-1])
                for n in networks.values(): n['Containers'].pop(args[-1], None)
                return b''
            if args[:3] == ['docker', 'network', 'rm']:
                mutations.append(args);networks.pop(args[-1]);return b''
            raise AssertionError('Unexpected mock command: ' + repr(args))
        return container, network, command, mutations

    def test_registration_precedes_creation_and_persists_no_secrets(self):
        with tempfile.TemporaryDirectory() as folder:
            owner, project = self.make_owner(folder)
            state = owner.path.read_text()
            self.assertIn(project, state)
            self.assertNotIn('never-persist', state)
            overlay = ci.json.loads(next(owner.work.glob('ownership-*.json')).read_text())
            self.assertEqual(overlay['services']['db']['labels'][ci.RUN_LABEL], owner.work.name)
            self.assertEqual(overlay['networks']['default']['labels'][ci.RUN_LABEL], owner.work.name)

    def test_project_collision_and_external_data_path_are_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            owner, project = self.make_owner(folder)
            with patch.object(ci.pg, 'command', return_value=b'd' * 64):
                with self.assertRaisesRegex(RuntimeError, 'already has'):
                    owner.register_project(compose=['docker','compose','-p','automation-portal-restore-'+'e'*12], env={},data_dir=owner.work/'restore/data')
            with self.assertRaisesRegex(RuntimeError, 'inside'):
                owner.register_project(compose=['docker','compose','-p',project],env={},data_dir=Path(folder)/'foreign')

    def test_success_removes_only_validated_ids_and_keeps_files(self):
        with tempfile.TemporaryDirectory() as folder:
            owner, project = self.make_owner(folder)
            c,n,command,mutations = self.model(owner,project)
            marker=owner.work/'data/keep';marker.write_text('keep')
            dump=owner.work/'fixture.dump';dump.write_bytes(b'keep dump')
            with patch.object(ci.pg,'command',side_effect=command): removed=owner.cleanup()
            self.assertEqual(removed,[c['Id'],n['Id']])
            self.assertEqual(mutations,[['docker','rm','-f',c['Id']],['docker','network','rm',n['Id']]])
            self.assertEqual(marker.read_text(),'keep');self.assertEqual(dump.read_bytes(),b'keep dump')

    def test_unexpected_resources_refuse_all_deletions(self):
        cases=('run','project','mount','extra-mount','name','service','endpoint','attachment','privileged','network-run','network-project','inspect-id')
        for case in cases:
            with self.subTest(case=case),tempfile.TemporaryDirectory() as folder:
                owner,project=self.make_owner(folder);c,n,command,mutations=self.model(owner,project)
                if case=='run':c['Config']['Labels'][ci.RUN_LABEL]='foreign'
                elif case=='project':c['Config']['Labels'][ci.PROJECT_LABEL]='foreign'
                elif case=='mount':c['Mounts'][0]['Source']=str(Path(folder)/'development-data')
                elif case=='extra-mount':c['Mounts'].append(dict(Type='volume',Source='foreign',Destination='/other'))
                elif case=='name':c['Name']='/other'
                elif case=='service':c['Config']['Labels']['com.docker.compose.service']='other'
                elif case=='endpoint':n['Containers']['d'*64]={}
                elif case=='attachment':c['NetworkSettings']['Networks']['foreign']={'NetworkID':'d'*64}
                elif case=='privileged':c['HostConfig']['Privileged']=True
                elif case=='network-run':n['Labels'][ci.RUN_LABEL]='foreign'
                elif case=='network-project':n['Labels'][ci.PROJECT_LABEL]='foreign'
                elif case=='inspect-id':c['Id']='f'*64
                with patch.object(ci.pg,'command',side_effect=command):
                    with self.assertRaises(RuntimeError):owner.cleanup()
                self.assertEqual(mutations,[])

    def test_partial_container_creation_can_be_cleaned_without_network_attachment(self):
        with tempfile.TemporaryDirectory() as folder:
            owner,project=self.make_owner(folder);c,n,command,mutations=self.model(owner,project)
            c['State']={'Status':'created'};c['NetworkSettings']['Networks']={}
            c['HostConfig']['NetworkMode']=project+'_default';n['Containers']={}
            with patch.object(ci.pg,'command',side_effect=command):owner.cleanup()
            self.assertEqual(len(mutations),2)

    def test_partial_cleanup_failure_retains_removed_ids(self):
        with tempfile.TemporaryDirectory() as folder:
            owner,project=self.make_owner(folder);c,n,command,mutations=self.model(owner,project)
            def fail_network(args,**kwargs):
                if args[:3]==['docker','network','rm']:raise RuntimeError('network busy')
                return command(args,**kwargs)
            with patch.object(ci.pg,'command',side_effect=fail_network),contextlib.redirect_stderr(io.StringIO()):
                with self.assertRaisesRegex(RuntimeError,'cleanup failed'):ci.finish_ci(owner,owner.work,None)
            report=ci.json.loads((owner.work/'cleanup.json').read_text())
            self.assertEqual(report['removed'],[c['Id']]);self.assertFalse(report['passed'])

    def test_changed_ids_between_preflights_refuse_deletion(self):
        with tempfile.TemporaryDirectory() as folder:
            owner,project=self.make_owner(folder);c,n,_,_=self.model(owner,project)
            with patch.object(owner,'snapshot',side_effect=[({c['Id']:c},{n['Id']:n}),({}, {})]),patch.object(ci.pg,'command') as command:
                with self.assertRaisesRegex(RuntimeError,'changed'):owner.cleanup()
            command.assert_not_called()

    def test_java_id_file_is_required_and_shared_cache_is_not_deleted(self):
        with tempfile.TemporaryDirectory() as folder:
            owner,project=self.make_owner(folder);c,n,command,mutations=self.model(owner,project)
            cache=Path(folder)/'shared-cache';cache.mkdir();(cache/'keep').write_text('cache')
            name='ax-flyway-app-'+owner.work.name[:12]+'-build'
            with patch.object(ci.pg,'command',return_value=b''):
                flags=owner.register_java(name,project,cache)
            self.assertIn('--cidfile',flags)
            c['Name']='/'+name;c['Mounts']=[dict(Type='bind',Source=str(owner.work/'api'),Destination='/app'),dict(Type='bind',Source=str(cache),Destination='/cache')]
            with patch.object(ci.pg,'command',side_effect=command):
                with self.assertRaisesRegex(RuntimeError,'ID file'):owner.cleanup()
            self.assertEqual(mutations,[])
            (owner.work/(name+'.cid')).write_text(c['Id'])
            with patch.object(ci.pg,'command',side_effect=command):owner.cleanup()
            self.assertEqual((cache/'keep').read_text(),'cache')

    def test_cleanup_failure_fails_success_but_preserves_original_failure(self):
        from unittest.mock import Mock
        for primary in (None,RuntimeError('original migration error')):
            with self.subTest(primary=primary),tempfile.TemporaryDirectory() as folder:
                work=Path(folder);secret=secrets.token_hex(32);owner=Mock()
                owner.cleanup.side_effect=RuntimeError('cleanup failed '+secret)
                with patch.object(ci.pg,'PRIVATE_VALUES',[secret]),contextlib.redirect_stderr(io.StringIO()):
                    if primary is None:
                        with self.assertRaisesRegex(RuntimeError,'cleanup failed'):ci.finish_ci(owner,work,primary)
                    else:ci.finish_ci(owner,work,primary)
                report=ci.json.loads((work/'reports/cleanup.json').read_text())
                self.assertFalse(report['passed']);self.assertNotIn(secret,(work/'reports/cleanup.json').read_text())

    def test_restore_callback_runs_before_initialization_even_on_failure(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);archive=root/'backup.dump';archive.write_bytes(b'dump')
            ci.pg.write_json(Path(str(archive)+'.json'),dict(format='postgres-custom',image='postgres:17',archive_sha256=ci.pg.sha256(archive)))
            events=[]
            def register(**kwargs):
                events.append('register')
                self.assertTrue(kwargs['data_dir'].is_dir())
                return kwargs['compose']+['-f','ownership.json']
            def fail(args,**kwargs):
                events.append('config');self.assertIn('ownership.json',args);raise RuntimeError('initialization rejected')
            with patch.object(ci.pg,'command',side_effect=fail):
                with self.assertRaisesRegex(RuntimeError,'initialization rejected'):
                    ci.pg.verify(archive,root/'restore',register_project=register)
            self.assertEqual(events,['register','config'])

    def test_legacy_restore_keeps_original_signature_and_stop_behavior(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder);archive=root/'backup.dump';archive.write_bytes(b'dump')
            ci.pg.write_json(Path(str(archive)+'.json'),dict(format='postgres-custom',image='postgres:17',archive_sha256=ci.pg.sha256(archive)))
            calls=[];counter=[0]
            def command(args,**kwargs):
                calls.append(args)
                if args[-3:]==['ps','--quiet','db']:
                    counter[0]+=1;return str(counter[0]).encode()
                return b''
            with patch.object(ci.pg,'command',side_effect=command),patch.object(ci.pg,'inspect_container',return_value={'bind_source':'same'}),patch.object(ci.pg,'fingerprints',return_value={'schema_sha256':'schema','data_sha256':'data'}),patch.object(ci.pg,'dump_db'):
                ci.pg.verify(archive,root/'restore')
            self.assertEqual(calls[-1][-4:],['stop','--timeout','10','db'])
            self.assertFalse(any('rm' in args or 'down' in args for args in calls))

    def run_main(self,folder,fail_stage=None,ci_mode=True,cleanup_failure=False,report_failure=False):
        from unittest.mock import Mock
        args=ci.argparse.Namespace(ci=ci_mode,gradle_build=True,test_root=Path(folder),gradle_cache=None)
        owner=Mock();owner.register_project.side_effect=lambda **kw:kw['compose']
        owner.cleanup.side_effect=RuntimeError('cleanup failure') if cleanup_failure else None
        owner.cleanup.return_value=[]
        fixture=[False]
        def fail(stage):
            if stage==fail_stage:raise RuntimeError('primary '+stage)
        def command(cmd,**kwargs):
            if 'config' in cmd:fail('configuration')
            return b''
        def boot(compose,env,work,label,*rest):fail({'migrate':'migration','restart':'restart','restored-startup':'restored-startup'}[label])
        def build(*a):fail('gradle-build');return {'tests':1}
        def sql(*a):fail('fixture');fixture[0]=True;return ''
        def dump(*a):fail('backup')
        def restore(archive,root,**kwargs):
            w=root/('d'*32);(w/'data').mkdir(parents=True)
            project='automation-portal-restore-'+w.name[:12]
            e={'POSTGRES_DB':'test','POSTGRES_USER':'test','POSTGRES_PASSWORD':'temporary'}
            (w/'restore.env').write_text(''.join(k+'='+v+'\n' for k,v in e.items()))
            (w/'startup.yaml').write_text('services: {}')
            if 'register_project' in kwargs:kwargs['register_project'](compose=['docker','compose','-p',project],env=e,data_dir=w/'data')
            fail('restore')
            ci.pg.write_json(w/'verification.json',dict(project=project,restore_verified=True))
        def query(*a):fail('identity');return '2'
        state={'counts':{},'flyway':[],'seed_records':[]}
        real_write_report=ci.write_report
        def write_report(path,value):
            if report_failure and path.name=='test-result.json':raise OSError('report disk failure')
            return real_write_report(path,value)
        with contextlib.ExitStack() as stack:
            stack.enter_context(patch.object(ci,'write_report',side_effect=write_report))
            for name,replacement in [('parse_args',lambda:args),('ResourceLedger',lambda *a,**k:owner),('boot',boot),('gradle_build',build),('sql',sql),('query',query),('migration_history',lambda *a:([],[])),('snapshot',lambda *a:state),('validate_fixture',lambda *a:None),('verify_v2_constraints',lambda *a:None),('development_state',lambda *a:None),('diagnostics',lambda *a:None)]:stack.enter_context(patch.object(ci,name,replacement))
            stack.enter_context(patch.object(ci.os,'name','posix'))
            stack.enter_context(patch.object(ci.shutil,'copytree'))
            stack.enter_context(patch.object(ci.pg,'command',side_effect=command))
            stack.enter_context(patch.object(ci.pg,'dump_db',side_effect=dump))
            stack.enter_context(patch.object(ci.pg,'sha256',return_value='checksum'))
            stack.enter_context(patch.object(ci.pg,'fingerprints',return_value={}))
            stack.enter_context(patch.object(ci.pg,'verify',side_effect=restore))
            stack.enter_context(contextlib.redirect_stdout(io.StringIO()))
            stack.enter_context(contextlib.redirect_stderr(io.StringIO()))
            error=None
            try:ci.main()
            except RuntimeError as caught:error=caught
        work=next(Path(folder).iterdir())
        return owner,work,error

    def test_success_and_each_failure_stage_always_cleanup_and_report(self):
        for stage in (None,'configuration','migration','gradle-build','fixture','restart','backup','restore','restored-startup','identity'):
            with self.subTest(stage=stage),tempfile.TemporaryDirectory() as folder:
                owner,work,error=self.run_main(folder,stage)
                owner.cleanup.assert_called_once()
                outcome=ci.json.loads((work/'reports/test-result.json').read_text())
                cleanup=ci.json.loads((work/'reports/cleanup.json').read_text())
                self.assertEqual(outcome['passed'],stage is None);self.assertTrue(cleanup['passed'])
                if stage is None:self.assertIsNone(error)
                else:self.assertIn('primary '+stage,str(error))
                if stage=='restore':self.assertEqual(owner.register_project.call_count,2)

    def test_main_preserves_primary_failure_and_fails_cleanup_only_error(self):
        for stage in (None,'migration'):
            with self.subTest(stage=stage),tempfile.TemporaryDirectory() as folder:
                owner,work,error=self.run_main(folder,stage,cleanup_failure=True)
                self.assertIn('primary migration' if stage else 'cleanup failed',str(error))
                self.assertFalse(ci.json.loads((work/'reports/cleanup.json').read_text())['passed'])

    def test_reporting_failure_never_prevents_cleanup_or_masks_primary_failure(self):
        for stage in (None,'migration'):
            with self.subTest(stage=stage),tempfile.TemporaryDirectory() as folder:
                owner,work,error=self.run_main(folder,stage,report_failure=True)
                owner.cleanup.assert_called_once()
                self.assertIn('primary migration' if stage else 'report collection failed',str(error))
                self.assertTrue(ci.json.loads((work/'cleanup.json').read_text())['passed'])

    def test_ci_java_stop_uses_verified_owner_instead_of_legacy_name_stop(self):
        with tempfile.TemporaryDirectory() as folder:
            owner,project=self.make_owner(folder)
            with patch.object(ci.ResourceLedger,'cleanup',return_value=[]) as cleanup,patch.object(ci.subprocess,'run') as run:
                ci.stop_java('probe',owner.work)
            cleanup.assert_called_once_with(java_name='probe');run.assert_not_called()

    def test_local_mode_never_invokes_ci_cleanup(self):
        with tempfile.TemporaryDirectory() as folder:
            owner,work,error=self.run_main(folder,ci_mode=False)
            self.assertIsNone(error);owner.cleanup.assert_not_called();owner.register_project.assert_not_called()
            self.assertFalse((work/'cleanup.json').exists())


class ProcessCleanupFailureTests(unittest.TestCase):
    """Real boot/build control flow; all process and Docker operations are mocked."""

    def exercise(self, mode, process, cleanup_failure=False, report_failure=False):
        secret = secrets.token_hex(32)
        with tempfile.TemporaryDirectory(prefix='ax-process-cleanup-') as folder:
            work = Path(folder)
            (work / 'resources.json').write_text('{}', encoding='utf-8')
            if mode == 'gradle':
                CiTests().build_fixture(work, secret=secret)
            result = subprocess.CompletedProcess(
                ['mock-java'], 23 if process == 'failure' else 0,
                b'ORIGINAL_STDOUT ', ('ORIGINAL_STDERR ' + secret).encode())
            timeout = subprocess.TimeoutExpired(
                ['mock-java'], 900, output=result.stdout, stderr=result.stderr)
            stderr = io.StringIO()
            with contextlib.ExitStack() as stack:
                stack.enter_context(patch.object(ci, 'java_command', return_value=(
                    ['mock-java'], {}, 'unique-owned-java')))
                stack.enter_context(patch.object(ci.ResourceLedger, '__init__', return_value=None))
                cleanup = stack.enter_context(patch.object(
                    ci.ResourceLedger, 'cleanup', return_value=[],
                    side_effect=RuntimeError('cleanup failed ' + secret) if cleanup_failure else None))
                run = stack.enter_context(patch.object(
                    ci.subprocess, 'run', return_value=result,
                    side_effect=timeout if process == 'timeout' else None))
                docker = stack.enter_context(patch.object(
                    ci.pg, 'command', side_effect=AssertionError('Real Docker call forbidden')))
                stack.enter_context(patch.object(ci.pg, 'PRIVATE_VALUES', [secret]))
                if report_failure:
                    reports = stack.enter_context(patch.object(
                        ci, 'collect_gradle_reports', side_effect=RuntimeError('report failed ' + secret)))
                stack.enter_context(contextlib.redirect_stdout(io.StringIO()))
                stack.enter_context(contextlib.redirect_stderr(stderr))
                with self.assertRaises(RuntimeError) as caught:
                    if mode == 'boot':
                        ci.boot([], {}, work, 'migrate', 'db', 'user', secret)
                    else:
                        ci.gradle_build([], {}, work, 'db', 'user', secret)
            message = str(caught.exception)
            if process == 'failure':
                self.assertIn('returncode=23', message)
                self.assertIn('migrate failed' if mode == 'boot' else 'Gradle build failed', message)
                self.assertIn('ORIGINAL_STDERR', message)
            elif process == 'timeout':
                self.assertIn('timed out after 900 seconds', message)
            elif cleanup_failure:
                self.assertIn('JAVA_CLEANUP_ERROR', message)
            else:
                self.assertIn('Gradle report collection failed', message)
            cleanup.assert_called_once_with(java_name='unique-owned-java')
            run.assert_called_once()
            docker.assert_not_called()
            log = work / ('migrate.log' if mode == 'boot' else 'gradle-build.log')
            self.assertTrue(log.is_file(), 'Save process output before cleanup can fail')
            text = log.read_text(encoding='utf-8')
            self.assertIn('ORIGINAL_STDOUT', text)
            self.assertIn('ORIGINAL_STDERR', text)
            self.assertIn('[REDACTED]', text)
            self.assertEqual('JAVA_CLEANUP_ERROR' in stderr.getvalue(), cleanup_failure)
            if report_failure:
                reports.assert_called_once_with(work)
                self.assertIn('GRADLE_REPORT_ERROR', stderr.getvalue())
            if mode == 'gradle' and not report_failure:
                self.assertTrue((work / 'reports/junit/TEST-example.xml').is_file())
                self.assertTrue((work / 'reports/html/index.html').is_file())
                self.assertIn('ORIGINAL_STDERR', (work / 'reports/gradle-build.log').read_text())
            formatted_error = ''.join(traceback.format_exception(caught.exception))
            for value in (message, stderr.getvalue(), text, formatted_error):
                self.assertNotIn(secret, value)
            for report in (work / 'reports').rglob('*'):
                if report.is_file():
                    self.assertNotIn(secret, report.read_text(encoding='utf-8'))

    def test_boot_process_failure_cleanup_success(self):
        self.exercise('boot', 'failure')

    def test_boot_process_success_cleanup_failure(self):
        self.exercise('boot', 'success', cleanup_failure=True)

    def test_boot_process_failure_cleanup_failure(self):
        self.exercise('boot', 'failure', cleanup_failure=True)

    def test_boot_timeout_cleanup_failure(self):
        self.exercise('boot', 'timeout', cleanup_failure=True)

    def test_gradle_process_failure_cleanup_success(self):
        self.exercise('gradle', 'failure')

    def test_gradle_process_success_cleanup_failure(self):
        self.exercise('gradle', 'success', cleanup_failure=True)

    def test_gradle_process_failure_cleanup_failure(self):
        self.exercise('gradle', 'failure', cleanup_failure=True)

    def test_gradle_timeout_cleanup_failure(self):
        self.exercise('gradle', 'timeout', cleanup_failure=True)

    def test_gradle_process_failure_report_failure(self):
        self.exercise('gradle', 'failure', report_failure=True)

    def test_gradle_timeout_report_failure(self):
        self.exercise('gradle', 'timeout', report_failure=True)

    def test_gradle_process_success_report_failure(self):
        self.exercise('gradle', 'success', report_failure=True)

    def test_gradle_cleanup_failure_report_failure(self):
        self.exercise('gradle', 'success', cleanup_failure=True, report_failure=True)

    def test_gradle_process_cleanup_and_report_failures(self):
        self.exercise('gradle', 'failure', cleanup_failure=True, report_failure=True)


if __name__ == "__main__":
    unittest.main()

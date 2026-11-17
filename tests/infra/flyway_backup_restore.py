"""Verify unchanged Spring Boot/Flyway and backups in isolated WSL/Linux.

Requires Docker, Python 3 and eclipse-temurin:21-jdk. Keeps test data and logs.
Never starts, stops, migrates or recreates the development Compose project.
With --ci, never even queries the development project or loads its .env.
"""
import argparse
import html
import importlib.util
import json
import os
import re
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile
import uuid
import zlib
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("pgops", ROOT / "ops/postgres.py")
pg = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pg)
nlp_spec = importlib.util.spec_from_file_location("flyway_nlp_checks", ROOT / "tests/infra/flyway_nlp_checks.py")
nlp = importlib.util.module_from_spec(nlp_spec)
nlp_spec.loader.exec_module(nlp)
TABLES = ("businesses areas org_units document_types users user_areas user_roles "
          "courses course_assignees task_templates tasks task_action_logs holidays "
          "audit_logs task_issues").split()


def redact(value):
    if isinstance(value, bytes):
        value = value.decode("utf-8", errors="replace")
    for secret in pg.PRIVATE_VALUES:
        if secret:
            value = value.replace(secret, "[REDACTED]")
    return value


def development_state(ci):
    if ci:
        return None
    original = ["docker", "compose", "-f", str(ROOT / "compose.yaml")]
    original_id = pg.command(original + ["ps", "-q", "db"]).decode().strip()
    return pg.inspect_container(original_id)


def diagnostics(compose, env, label, work=None):
    """Only explicit test projects; never dump Compose config or container env."""
    print(f"DIAGNOSTICS: {label}", file=sys.stderr, flush=True)
    for args in (["ps", "--all"], ["logs", "--no-color", "--tail", "100", "db"]):
        try:
            result = subprocess.run(compose + args, env=env, cwd=ROOT,
                                    capture_output=True, timeout=30)
            text = redact(result.stdout + result.stderr)
            print(text, file=sys.stderr, flush=True)
            if work is not None:
                with (work / 'docker-diagnostics.log').open('a', encoding='utf-8') as stream:
                    stream.write(label + '\n' + text + '\n')
        except (OSError, subprocess.TimeoutExpired) as error:
            print(redact(str(error)), file=sys.stderr, flush=True)


RUN_LABEL = "automation.flyway.run"
PROJECT_LABEL = "com.docker.compose.project"


class ResourceLedger:
    """CI-only ownership ledger. No secrets, broad deletes, or filesystem cleanup."""

    def __init__(self, work, create=False):
        self.work = work.resolve()
        self.path = self.work / 'resources.json'
        if create:
            if not re.fullmatch(r'[0-9a-f]{32}', work.name):
                raise RuntimeError('Invalid Flyway execution UUID.')
            pg.write_json(self.path, dict(run_id=work.name, projects=[], applications=[]))
        self.load()

    def load(self):
        self.state = json.loads(self.path.read_text(encoding='utf-8'))
        if self.state['run_id'] != self.work.name:
            raise RuntimeError('Ownership ledger execution UUID mismatch.')

    def save(self):
        self.path.write_text(json.dumps(self.state, indent=2) + '\n', encoding='utf-8')

    def listed(self, kind, label):
        command = (['docker', 'ps', '-aq', '--no-trunc'] if kind == 'container'
                   else ['docker', 'network', 'ls', '-q', '--no-trunc'])
        values = pg.command(command + ['--filter', 'label=' + label]).decode().split()
        if any(not re.fullmatch(r'[0-9a-f]{64}', value) for value in values):
            raise RuntimeError('Invalid Docker resource ID.')
        return set(values)

    def register_project(self, *, compose, env, data_dir):
        self.load()
        project = compose[compose.index('-p') + 1] if '-p' in compose else compose[compose.index('--project-name') + 1]
        data_dir = Path(data_dir).resolve()
        if not data_dir.is_relative_to(self.work) or data_dir == self.work:
            raise RuntimeError('Test DB mount must be inside this execution directory.')
        if any(row['project'] == project for row in self.state['projects']):
            raise RuntimeError('Duplicate test project registration.')
        if not re.fullmatch(r'ax-(?:flyway|portal-restore)-[0-9a-f]{12}', project):
            raise RuntimeError('Unexpected test project name.')
        if self.listed('container', PROJECT_LABEL + '=' + project) or self.listed('network', PROJECT_LABEL + '=' + project):
            raise RuntimeError('Test project already has Docker resources; refusing reuse.')
        overlay = self.work / ('ownership-' + project + '.json')
        pg.write_json(overlay, {'services': {'db': {'labels': {RUN_LABEL: self.work.name}}},
                               'networks': {'default': {'labels': {RUN_LABEL: self.work.name}}}})
        result = compose + ['-f', str(overlay)]
        self.state['projects'].append(dict(project=project, data_dir=str(data_dir)))
        self.save()  # Registration precedes config/up, including partial startup failures.
        return result

    def register_java(self, name, project, cache):
        self.load()
        if project not in {row['project'] for row in self.state['projects']}:
            raise RuntimeError('Java container must use a registered test project.')
        if not name.startswith('ax-flyway-app-' + self.work.name[:12] + '-'):
            raise RuntimeError('Unexpected Java container name.')
        if any(row['name'] == name for row in self.state['applications']):
            raise RuntimeError('Duplicate Java registration.')
        existing = pg.command(['docker', 'ps', '-aq', '--no-trunc', '--filter', 'name=^/' + name + '$']).strip()
        if existing:
            raise RuntimeError('Java container name already exists.')
        cidfile = self.work / (name + '.cid')
        if cidfile.exists():
            raise RuntimeError('Refusing existing Java container ID file.')
        self.state['applications'].append(dict(name=name, project=project, cidfile=str(cidfile),
                                               mounts={'/app': str(self.work / 'api'), '/cache': str(Path(cache).resolve())}))
        self.save()
        return ['--label', RUN_LABEL + '=' + self.work.name, '--label', PROJECT_LABEL + '=' + project,
                '--cidfile', str(cidfile)]

    def inspect(self, kind, resource_id):
        prefix = ['docker', 'inspect'] if kind == 'container' else ['docker', 'network', 'inspect']
        rows = json.loads(pg.command(prefix + [resource_id]))
        if len(rows) != 1 or rows[0].get('Id') != resource_id:
            raise RuntimeError('Docker inspect ID mismatch.')
        return rows[0]

    def snapshot(self):
        self.load()
        projects = {row['project']: row for row in self.state['projects']}
        containers = self.listed('container', RUN_LABEL + '=' + self.work.name)
        networks = self.listed('network', RUN_LABEL + '=' + self.work.name)
        for project in projects:
            containers |= self.listed('container', PROJECT_LABEL + '=' + project)
            networks |= self.listed('network', PROJECT_LABEL + '=' + project)
        # A previously observed ID cannot evade validation by losing both labels.
        for kind, seen, current in [('container', self.state.get('observed_container_ids', []), containers),
                                    ('network', self.state.get('observed_network_ids', []), networks)]:
            for resource_id in set(seen) - current:
                command = (['docker', 'ps', '-aq', '--no-trunc'] if kind == 'container'
                           else ['docker', 'network', 'ls', '-q', '--no-trunc'])
                present = pg.command(command + ['--filter', 'id=' + resource_id]).decode().split()
                if present and present != [resource_id]:
                    raise RuntimeError('Recorded resource ID lookup mismatch.')
                current.update(present)
        net_rows = {}
        for resource_id in sorted(networks):
            obj = self.inspect('network', resource_id)
            labels = obj.get('Labels') or {}
            project = labels.get(PROJECT_LABEL)
            if (project not in projects or labels.get(RUN_LABEL) != self.work.name
                or obj.get('Name') != project + '_default' or labels.get('com.docker.compose.network') != 'default'
                or obj.get('Driver') != 'bridge' or obj.get('Scope') != 'local'):
                raise RuntimeError('Unexpected test network ownership or configuration.')
            if set(obj.get('Containers') or {}) - containers:
                raise RuntimeError('Unexpected container connected to test network; refusing cleanup.')
            net_rows[resource_id] = obj
        container_rows = {}
        for resource_id in sorted(containers):
            obj = self.inspect('container', resource_id)
            labels = obj.get('Config', {}).get('Labels') or {}
            project = labels.get(PROJECT_LABEL)
            if project not in projects or labels.get(RUN_LABEL) != self.work.name:
                raise RuntimeError('Unexpected container project or execution label.')
            name = obj.get('Name', '').lstrip('/')
            app = next((row for row in self.state['applications'] if row['name'] == name), None)
            if app:
                cidfile = Path(app['cidfile'])
                if app['project'] != project or not cidfile.is_file() or cidfile.read_text().strip() != resource_id:
                    raise RuntimeError('Java container ID does not match its recorded ID file.')
                mounts = app['mounts']
            else:
                if name != project + '-db-1' or labels.get('com.docker.compose.service') != 'db':
                    raise RuntimeError('Unexpected container in test project.')
                mounts = {'/var/lib/postgresql/data': projects[project]['data_dir']}
            actual = obj.get('Mounts', [])
            if (len(actual) != len(mounts) or any(m.get('Type') != 'bind' or m.get('Destination') not in mounts
                or Path(m.get('Source', '')).resolve() != Path(mounts[m['Destination']]).resolve() for m in actual)):
                raise RuntimeError('Test container bind mount mismatch.')
            attached = obj.get('NetworkSettings', {}).get('Networks', {})
            unattached_created = (not attached and obj.get('State', {}).get('Status') in ('created', 'exited', 'dead')
                                  and obj.get('HostConfig', {}).get('NetworkMode') == project + '_default')
            if not unattached_created and (len(attached) != 1 or any(
                n != project + '_default' or entry.get('NetworkID') not in net_rows
                or net_rows[entry['NetworkID']]['Name'] != n for n, entry in attached.items())):
                raise RuntimeError('Unexpected test container network attachment.')
            if obj.get('HostConfig', {}).get('PortBindings') or obj.get('HostConfig', {}).get('Privileged'):
                raise RuntimeError('Unexpected test container host access.')
            container_rows[resource_id] = obj
        self.state['observed_container_ids'] = sorted(set(self.state.get('observed_container_ids', [])) | set(container_rows))
        self.state['observed_network_ids'] = sorted(set(self.state.get('observed_network_ids', [])) | set(net_rows))
        self.save()
        return container_rows, net_rows

    def cleanup(self, java_name=None):
        containers, networks = self.snapshot()  # Validate ALL resources before the first deletion.
        second_containers, second_networks = self.snapshot()
        if containers != second_containers or networks != second_networks:
            # State/health counters can change normally: compare only safety-relevant fields below.
            def safety(rows, kind):
                if kind == 'network':
                    return {k: (v.get('Name'), v.get('Labels'), sorted(v.get('Containers') or {})) for k,v in rows.items()}
                return {k: (v.get('Name'), v.get('Config', {}).get('Labels'), v.get('Mounts'),
                            sorted(v.get('NetworkSettings', {}).get('Networks', {}))) for k,v in rows.items()}
            if safety(containers, 'container') != safety(second_containers, 'container') or safety(networks, 'network') != safety(second_networks, 'network'):
                raise RuntimeError('Test resource ownership changed during cleanup validation.')
        removed = []
        for resource_id, obj in second_containers.items():
            if java_name and obj['Name'].lstrip('/') != java_name:
                continue
            pg.command(['docker', 'rm', '-f', resource_id])  # No -v, no name/prefix selection.
            removed.append(resource_id)
            self.state.setdefault('removed_ids', []).append(resource_id)
            self.save()
        if not java_name:
            for resource_id in second_networks:
                # Docker also refuses removal if an endpoint appeared after validation.
                pg.command(['docker', 'network', 'rm', resource_id])
                removed.append(resource_id)
                self.state.setdefault('removed_ids', []).append(resource_id)
                self.save()
            remaining_containers, remaining_networks = self.snapshot()
            if remaining_containers or remaining_networks:
                raise RuntimeError('Owned test resources remain after cleanup.')
        return list(self.state.get('removed_ids', []))


def write_report(path, value):
    path.parent.mkdir(exist_ok=True)
    path.write_text(redact(json.dumps(value, ensure_ascii=False, indent=2)) + '\n', encoding='utf-8')


def finish_ci(owner, work, failure):
    """Report cleanup separately; never replace the original test exception."""
    report = dict(run_id=work.name, passed=False, removed=[])
    try:
        report['removed'] = owner.cleanup()
        report['passed'] = True
    except (RuntimeError, OSError, ValueError, subprocess.TimeoutExpired) as error:
        report['error'] = redact(str(error))
        if isinstance(getattr(owner, 'state', None), dict):
            report['removed'] = list(owner.state.get('removed_ids', []))
        print('CLEANUP_ERROR: ' + report['error'], file=sys.stderr, flush=True)
    try:
        write_report(work / 'cleanup.json', report)
        write_report(work / 'reports/cleanup.json', report)
    except (OSError, ValueError) as error:
        print('CLEANUP_REPORT_ERROR: ' + redact(str(error)), file=sys.stderr)
        if failure is None:
            raise RuntimeError('Cleanup report could not be written.') from error
    if not report['passed'] and failure is None:
        raise RuntimeError('CI resource cleanup failed; see reports/cleanup.json')


def clean_env(inherited=None):
    env = dict(os.environ if inherited is None else inherited)
    for key in list(env):
        if key.startswith(("COMPOSE_", "POSTGRES_", "SPRING_", "PG", "AUTH_", "TEST_LOGIN_", "SESSION_", "PORTAL_AUTH_", "SERVER_SERVLET_SESSION_")):
            env.pop(key)
    env["COMPOSE_DISABLE_ENV_FILE"] = "1"
    return env


def sql(compose, env, stream):
    return pg.exec_db(compose, ["sh", "-c", '''
export PGPASSWORD="$POSTGRES_PASSWORD"
exec psql -h db -U "$POSTGRES_USER" -d "$POSTGRES_DB" -X -At -v ON_ERROR_STOP=1
'''], env=env, input_file=stream).decode().strip()


def query(compose, env, statement, work):
    path = work / ("query-" + uuid.uuid4().hex + ".sql")
    path.write_text(statement, encoding="utf-8")
    with path.open("rb") as stream:
        return sql(compose, env, stream)


def version_key(version):
    if not re.fullmatch(r"[0-9]+(?:[._][0-9]+)*", version or ""):
        raise RuntimeError("Unsupported migration version: " + repr(version))
    parts = [int(part) for part in re.split(r"[._]", version)]
    while len(parts) > 1 and parts[-1] == 0:
        parts.pop()
    return tuple(parts)


def migration_manifest(directory):
    """Versioned SQL only; match Flyway CRC32 (UTF-8, BOM/line endings ignored)."""
    migrations = []
    for path in sorted(directory.rglob('*.sql')):
        match = re.fullmatch(r'V([0-9]+(?:[._][0-9]+)*)__.+\.sql', path.name)
        if not match:
            raise RuntimeError('Unsupported migration filename; explicit review required: ' + path.name)
        text = path.read_text(encoding='utf-8-sig').replace('\r\n','\n').replace('\r','\n')
        checksum = zlib.crc32(''.join(text.split('\n')).encode('utf-8'))
        if checksum >= 2 ** 31:
            checksum -= 2 ** 32
        migrations.append(dict(version=match.group(1).replace('_','.'),
                               script=path.relative_to(directory).as_posix(), checksum=checksum))
    migrations.sort(key=lambda row: version_key(row['version']))
    keys = [version_key(row['version']) for row in migrations]
    if not migrations or keys[0] != (1,) or len(keys) != len(set(keys)):
        raise RuntimeError('Migration manifest must contain V1 and unique versions.')
    return migrations


def validate_history(rows, expected):
    if not isinstance(rows, list) or len(rows) != len(expected):
        raise RuntimeError('Flyway history does not match the migration manifest (missing/extra rows).')
    for rank, (actual, source) in enumerate(zip(rows, expected), 1):
        if (actual.get('installed_rank') != rank or actual.get('success') is not True
            or actual.get('type') != 'SQL' or actual.get('script') != source['script']
            or actual.get('checksum') != source['checksum']
            or version_key(actual.get('version')) != version_key(source['version'])):
            raise RuntimeError('Flyway history mismatch at migration ' + source['script'])
    return rows


def expected_tables(manifest):
    return TABLES + (['seed_records'] if any(version_key(r['version']) == (2,) for r in manifest) else []) + nlp.table_names(manifest)


def migration_history(compose, env, work):
    manifest = migration_manifest(work / 'api/src/main/resources/db/migration')
    history = query(compose, env, "SELECT coalesce(json_agg(h ORDER BY installed_rank),'[]'::json) FROM "
                    "(SELECT installed_rank,version,type,script,checksum,success FROM "
                    "public.flyway_schema_history) h;", work)
    return validate_history(json.loads(history), manifest), manifest


def snapshot(compose, env, work):
    history, manifest = migration_history(compose, env, work)
    tables = expected_tables(manifest)
    present = query(compose, env, "SELECT to_regclass('public.seed_records') IS NOT NULL;", work)
    if (present == 't') != ('seed_records' in tables):
        raise RuntimeError('seed_records presence differs from the migration manifest.')
    counts_sql = " UNION ALL ".join(
        f"SELECT '{table}' AS name, count(*) AS rows FROM public.{table}" for table in tables)
    rows = query(compose, env, f"SELECT row_to_json(t) FROM ({counts_sql}) t;", work).splitlines()
    counts = {row['name']: row['rows'] for row in map(json.loads, rows)}
    seed = []
    if 'seed_records' in tables:
        seed = json.loads(query(compose, env, "SELECT coalesce(json_agg(x ORDER BY table_name,row_id),'[]'::json) "
                                "FROM (SELECT table_name,row_id FROM public.seed_records) x;", work))
    result = dict(counts=counts, flyway=history, seed_records=seed)
    statement = nlp.payload_sql(manifest)
    if statement:
        result['nlp_payload'] = nlp.canonical_payload(json.loads(query(compose, env, statement, work)))
    return result


def validate_fixture(state):
    expected = {table: (2 if table == 'task_action_logs' else 1) for table in TABLES}
    seed = []
    if 'seed_records' in state['counts']:
        expected['seed_records'] = 3
        seed = [dict(table_name=table,row_id=1) for table in ('courses','tasks','users')]
    manifest = state.get('flyway', [])
    expected.update(nlp.fixture_counts(manifest))
    if state['counts'] != expected or state['seed_records'] != seed:
        raise RuntimeError('Unexpected fixture row counts or seed_records payload.')
    if nlp.versions(manifest):
        nlp.validate_payload(manifest, state.get('nlp_payload', {}))


def verify_v2_constraints(compose, env, work, manifest):
    if any(version_key(row['version']) == (2,) for row in manifest):
        with (ROOT / 'tests/infra/flyway-v2-constraints.sql').open('rb') as stream:
            sql(compose, env, stream)
        print('V2_CONSTRAINTS_OK: exact SQLSTATE and constraint names; positive roles allowed', flush=True)


def java_command(compose, env, work, label, database, user, password):
    container = pg.command(compose + ["ps", "-q", "db"], env=env).decode().strip()
    networks = json.loads(pg.command(["docker", "inspect", "--format",
                                     "{{json .NetworkSettings.Networks}}", container]))
    run_env = clean_env(env)
    for key in ('JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', 'JAVA_OPTS', 'GRADLE_OPTS', 'GRADLE_USER_HOME'):
        run_env.pop(key, None)
    # Exercise the merged backend's test-auth configuration, never developer credentials.
    auth_password = secrets.token_hex(32)
    pg.PRIVATE_VALUES.append(auth_password)
    run_env.update(AUTH_MODE='test', TEST_LOGIN_PASSWORD=auth_password,
                   AUTH_ALLOWED_ORIGINS='http://localhost:5173,http://localhost:8080',
                   SESSION_COOKIE_SECURE='false')
    run_env.update(SPRING_DATASOURCE_URL=f"jdbc:postgresql://db:5432/{database}",
                   SPRING_DATASOURCE_USERNAME=user, SPRING_DATASOURCE_PASSWORD=password,
                   GRADLE_USER_HOME="/cache")
    cache = (work / "gradle-cache-path.txt").read_text(encoding="utf-8")
    name = "ax-flyway-app-" + work.name[:12] + "-" + label
    args = ["docker", "run", "--rm", "--name", name, "--network", next(iter(networks)),
            "--mount", f"type=bind,source={work / 'api'},target=/app",
            "--mount", f"type=bind,source={cache},target=/cache", "-w", "/app"]
    if (work / 'resources.json').is_file():
        owner = ResourceLedger(work)
        project = next(row['project'] for row in owner.state['projects']
                       if row['project'] + '_default' == next(iter(networks)))
        args += owner.register_java(name, project, cache)
    for key in ("SPRING_DATASOURCE_URL", "SPRING_DATASOURCE_USERNAME",
                "SPRING_DATASOURCE_PASSWORD", "GRADLE_USER_HOME", "AUTH_MODE",
                "TEST_LOGIN_PASSWORD", "AUTH_ALLOWED_ORIGINS", "SESSION_COOKIE_SECURE"):
        args += ["-e", key]
    args += ["eclipse-temurin:21-jdk", "bash", "./gradlew", "--no-daemon",
             "--console=plain", "--stacktrace"]
    return args, run_env, name



def stop_java(name, work=None):
    """Keep the original failure visible if Docker cleanup also times out."""
    active_error = sys.exc_info()[1]
    try:
        if work is not None and (work / 'resources.json').is_file():
            ResourceLedger(work).cleanup(java_name=name)
            return
        subprocess.run(['docker', 'stop', '--time', '10', name],
                       capture_output=True, timeout=45)
    except (RuntimeError, OSError, ValueError, subprocess.TimeoutExpired) as error:
        message = 'JAVA_CLEANUP_ERROR: ' + redact(str(error))
        print(message, file=sys.stderr, flush=True)
        if active_error is None:
            # The raw cause may contain credentials; publish only the redacted error.
            raise RuntimeError(message) from None


def boot(compose, env, work, label, database, user, password):
    args, run_env, name = java_command(compose, env, work, label, database, user, password)
    # One-shot migration checks must exit instead of retaining scheduler threads.
    args += ['bootRun', '--args=--spring.main.web-application-type=none '
             '--portal.nlp.retention-cleanup.enabled=false']
    print(f"BOOT_START: {label}", flush=True)
    try:
        try:
            result = subprocess.run(args, env=run_env, cwd=ROOT, capture_output=True, timeout=900)
        except subprocess.TimeoutExpired as error:
            log = redact((error.stdout or b"") + (error.stderr or b""))
            (work / f"{label}.log").write_text(log, encoding="utf-8")
            raise RuntimeError(f"{label} timed out after 900 seconds") from error
        # Persist output and make a nonzero exit an active exception BEFORE cleanup.
        log = redact(result.stdout + result.stderr)
        (work / f"{label}.log").write_text(log, encoding="utf-8")
        if result.returncode:
            raise RuntimeError(f"{label} failed (returncode={result.returncode}); "
                               f"sanitized log: {work / (label + '.log')}\n"
                               + "\n".join(log.splitlines()[-18:]))
    finally:
        # Also stop this exact test application on timeout; --rm removes it.
        stop_java(name, work)
    print(f"BOOT_OK: {label}", flush=True)


def collect_gradle_reports(work):
    """Only sanitized text reports enter the upload directory; never copy the work tree."""
    output = work / 'reports'
    output.mkdir(exist_ok=True)
    totals = dict(tests=0, failures=0, errors=0, skipped=0)
    sources = [(work / 'api/build/test-results/test', 'junit', {'.xml'}),
               (work / 'api/build/reports/tests/test', 'html', {'.html', '.css', '.js'})]
    for source, label, extensions in sources:
        for path in sorted(source.rglob('*')):
            if not path.is_file() or path.suffix not in extensions:
                continue
            if path.is_symlink() or not path.resolve().is_relative_to(source.resolve()):
                raise RuntimeError('Refusing a report outside the expected report directory.')
            relative = path.relative_to(source)
            if any(value and value in str(relative) for value in pg.PRIVATE_VALUES):
                raise RuntimeError('Report filename contains a credential; refusing upload.')
            text = path.read_text(encoding='utf-8')
            for value in pg.PRIVATE_VALUES:
                if value:
                    for encoded in (value, html.escape(value), html.escape(value, quote=False),
                                    json.dumps(value)[1:-1]):
                        text = text.replace(encoded, '[REDACTED]')
            if path.suffix == '.xml':
                suite = ET.fromstring(text)
                if suite.tag != 'testsuite':
                    raise RuntimeError('Unexpected JUnit XML structure.')
                for key in totals:
                    count = int(suite.get(key, '0'))
                    if count < 0:
                        raise RuntimeError('Invalid JUnit test count.')
                    totals[key] += count
            destination = output / label / relative
            destination.parent.mkdir(parents=True, exist_ok=True)
            with pg.exclusive_file(destination) as stream:
                stream.write(text.encode('utf-8'))
    log = work / 'gradle-build.log'
    if log.is_file():
        with pg.exclusive_file(output / log.name) as stream:
            stream.write(redact(log.read_bytes()).encode('utf-8'))
    return totals


def gradle_build(compose, env, work, database, user, password):
    args, run_env, name = java_command(compose, env, work, 'gradle-build', database, user, password)
    args.append('build')
    print('GRADLE_BUILD_START', flush=True)
    try:
        try:
            result = subprocess.run(args, env=run_env, cwd=ROOT, capture_output=True, timeout=900)
            log = redact(result.stdout + result.stderr)
        except subprocess.TimeoutExpired as error:
            (work / 'gradle-build.log').write_text(
                redact((error.stdout or b'') + (error.stderr or b'')), encoding='utf-8')
            raise RuntimeError('Gradle build timed out after 900 seconds') from error
        (work / 'gradle-build.log').write_text(log, encoding='utf-8')
        if result.returncode:
            raise RuntimeError(f'Gradle build failed (returncode={result.returncode}); '
                               + 'sanitized report: ' + str(work / 'reports')
                               + '\n' + '\n'.join(log.splitlines()[-30:]))
    finally:
        try:
            # Stop only this invocation, including a timed-out Gradle/test JVM.
            stop_java(name, work)
        finally:
            # Collection must not replace a process, timeout, or cleanup exception.
            active_error = sys.exc_info()[1]
            try:
                totals = collect_gradle_reports(work)
            except Exception as error:
                message = 'GRADLE_REPORT_ERROR: ' + redact(str(error))
                print(message, file=sys.stderr, flush=True)
                if active_error is None:
                    raise RuntimeError('Gradle report collection failed; ' + message) from None
    if totals['tests'] == 0 or any(totals[key] for key in ('failures', 'errors', 'skipped')):
        raise RuntimeError('JUnit must execute tests with zero failures/errors/skips: ' + json.dumps(totals))
    if not any((work / 'api/build/libs').glob('*.jar')):
        raise RuntimeError('Gradle build produced no JAR.')
    pg.write_json(work / 'reports/gradle-build.json', dict(passed=True, **totals))
    print('GRADLE_BUILD_OK: ' + json.dumps(totals), flush=True)
    return totals


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--test-root", type=Path, default=Path(tempfile.gettempdir()) / "ax-flyway-tests")
    parser.add_argument("--gradle-cache", type=Path,
                        help="Optional external/ignored Gradle cache for repeated runs")
    parser.add_argument("--ci", action="store_true",
                        help="No development DB/.env access; storage must be outside the repository")
    parser.add_argument('--gradle-build', action='store_true',
                        help='Run JUnit and full Gradle build after migration validation, before fixture insertion')
    return parser.parse_args()


def main():
    args = parse_args()
    if os.name != "posix":
        raise RuntimeError("Run inside WSL/Linux with Linux filesystem test storage.")
    if args.ci:
        for path in (args.test_root, args.gradle_cache):
            if path is not None and path.resolve().is_relative_to(ROOT):
                raise RuntimeError("CI storage must be outside the repository.")
        print("CI_MODE: development DB and .env are not queried", flush=True)
    os.umask(0o077)
    work = pg.storage_dir(args.test_root) / uuid.uuid4().hex
    work.mkdir()
    print(f"TEST_DIRECTORY: {work}", flush=True)
    for name in ("data", "gradle"):
        (work / name).mkdir()
    cache = pg.storage_dir(args.gradle_cache) if args.gradle_cache else work / "gradle"
    shutil.copytree(ROOT / "apps/api", work / "api",
                    ignore=shutil.ignore_patterns("build", ".gradle", ".env", ".env.*"))
    # The path is retained in the work directory; no repository build output.
    (work / "gradle-cache-path.txt").write_text(str(cache), encoding="utf-8")
    env = clean_env()
    password = secrets.token_hex(32)
    pg.PRIVATE_VALUES.append(password)
    env.update(POSTGRES_DB="automation_portal_flyway_test", POSTGRES_USER="ax_flyway_test",
               POSTGRES_PASSWORD=password, POSTGRES_DATA_DIR=str(work / "data"))
    envfile = work / "test.env"
    envfile.write_text("".join(f"{k}={v}\n" for k, v in env.items() if k.startswith("POSTGRES_")))
    project = "ax-flyway-" + work.name[:12]
    compose = ["docker", "compose", "-p", project, "--env-file", str(envfile),
               "-f", str(ROOT / "compose.yaml"), "-f", str(ROOT / "infra/compose/ci.yaml")]
    original_before = development_state(args.ci)
    target = None
    target_env = None
    owner = ResourceLedger(work, create=True) if args.ci else None
    stage = 'configuration'
    failure = None
    passed = False
    try:
        if owner:
            compose = owner.register_project(compose=compose, env=env, data_dir=work / 'data')
        pg.command(compose + ["config", "--quiet"], env=env)
        pg.command(compose + ["up", "-d", "--wait", "--wait-timeout", "120", "db"], env=env)
        if owner:
            owner.snapshot()
        stage = 'migration'
        boot(compose, env, work, "migrate", env["POSTGRES_DB"], env["POSTGRES_USER"], password)
        history, manifest = migration_history(compose, env, work)
        print('MIGRATIONS_OK: ' + json.dumps(history), flush=True)
        build_result = None
        stage = 'gradle-build'
        if args.gradle_build:
            empty = snapshot(compose, env, work)
            nlp.validate_pristine(empty)
            build_result = gradle_build(compose, env, work, env['POSTGRES_DB'], env['POSTGRES_USER'], password)
            if snapshot(compose, env, work) != empty:
                raise RuntimeError('JUnit changed business data or Flyway history before fixture insertion.')
        stage = 'fixture'
        with (ROOT / "tests/infra/flyway-backup-fixture.sql").open("rb") as stream:
            sql(compose, env, stream)
        nlp.execute_file('flyway-nlp-fixture.sql', manifest, compose, env, sql, temp_dir=work)
        before = snapshot(compose, env, work)
        validate_fixture(before)
        nlp_sequences = nlp.capture_sequences(manifest, compose, env, work, query)
        nlp.validate_sequences(manifest, nlp_sequences)
        verify_v2_constraints(compose, env, work, manifest)
        nlp.execute_file('flyway-nlp-constraints.sql', manifest, compose, env, sql, temp_dir=work)
        nlp.require_sequences(manifest, nlp_sequences, compose, env, work, query)
        if snapshot(compose, env, work) != before:
            raise RuntimeError('Constraint checks changed fixture data or Flyway history.')
        print("FIXTURE_OK: " + json.dumps(before, sort_keys=True), flush=True)
        stage = 'restart'
        boot(compose, env, work, "restart", env["POSTGRES_DB"], env["POSTGRES_USER"], password)
        if snapshot(compose, env, work) != before:
            raise RuntimeError("Repeated Spring Boot startup changed history or counts.")
        nlp.require_sequences(manifest, nlp_sequences, compose, env, work, query)
        stage = 'backup'
        archive = work / "flyway-fixture.dump"
        pg.dump_db(compose, archive, env)
        metadata = {"format": "postgres-custom", "image": "postgres:17",
                    "archive_sha256": pg.sha256(archive), **pg.fingerprints(compose, archive, env)}
        pg.write_json(Path(str(archive) + ".json"), metadata)
        stage = 'restore'
        if owner:
            pg.verify(archive, work / 'restore', register_project=owner.register_project)
        else:
            pg.verify(archive, work / 'restore')
        restored_work = next((work / "restore").iterdir())
        verification = json.loads((restored_work / "verification.json").read_text())
        target_env = clean_env()
        credentials = dict(line.split("=", 1) for line in
                           (restored_work / "restore.env").read_text().splitlines())
        target_env.update(credentials)
        target = ["docker", "compose", "-p", verification["project"], "--env-file",
                  str(restored_work / "restore.env"), "-f", str(ROOT / "compose.yaml"),
                  "-f", str(ROOT / "infra/compose/ci.yaml"), "-f", str(restored_work / "startup.yaml")]
        if owner:
            target += ['-f', str(work / ('ownership-' + verification['project'] + '.json'))]
        stage = 'restored-startup'
        pg.command(target + ["up", "-d", "--wait", "--wait-timeout", "120", "db"], env=target_env)
        if snapshot(target, target_env, work) != before:
            raise RuntimeError("Restored table counts or Flyway history differ.")
        nlp.require_sequences(manifest, nlp_sequences, target, target_env, work, query)
        boot(target, target_env, work, "restored-startup", credentials["POSTGRES_DB"],
             credentials["POSTGRES_USER"], credentials["POSTGRES_PASSWORD"])
        if snapshot(target, target_env, work) != before:
            raise RuntimeError("Restored startup changed history or counts.")
        nlp.execute_file('flyway-nlp-constraints.sql', manifest, target, target_env, sql, temp_dir=work)
        if snapshot(target, target_env, work) != before:
            raise RuntimeError("Restored NLP constraints changed fixture data or history.")
        nlp.require_sequences(manifest, nlp_sequences, target, target_env, work, query)
        stage = 'identity'
        next_id = query(target, target_env, "INSERT INTO businesses(name) VALUES "
                        "('infra-sequence-check') RETURNING id;", work).splitlines()[0]
        if next_id != "2":
            raise RuntimeError("Restored identity sequence did not continue at 2.")
        nlp_next_ids = nlp.verify_next_ids(manifest, nlp_sequences, target, target_env, work, query)
        pg.write_json(work / "result.json", {"passed": True, "snapshot": before,
                      "restored_next_business_id": next_id, "nlp_sequences": nlp_sequences,
                      "restored_nlp_next_ids": nlp_next_ids, "archive": str(archive),
                      "verification": verification, "gradle_build": build_result})
        passed = True
        print("PASS: source-matched Flyway history, 15-table fixture + optional seed_records + V10-V20 payloads, restart, backup/restore, persistence, restored startup, identity", flush=True)
    except BaseException as error:
        failure = redact(str(error))
        diagnostics(compose, env, "migration/fixture DB", work)
        for folder in sorted((work / "restore").glob("*")):
            if (folder / "restore.env").is_file() and (folder / "startup.yaml").is_file():
                failed_restore = ["docker", "compose", "-p", "automation-portal-restore-" + folder.name[:12],
                                  "--env-file", str(folder / "restore.env"),
                                  "-f", str(ROOT / "compose.yaml"),
                                  "-f", str(ROOT / "infra/compose/ci.yaml"),
                                  "-f", str(folder / "startup.yaml")]
                diagnostics(failed_restore, clean_env(), "restore DB", work)
        for path in sorted(work.glob("*.log")):
            print(f"APPLICATION_LOG: {path.name}", file=sys.stderr)
            print("\n".join(redact(path.read_bytes()).splitlines()[-200:]),
                  file=sys.stderr, flush=True)
        raise
    finally:
        active_failure = sys.exc_info()[1]
        report_error = None
        try:
            outcome = dict(run_id=work.name, passed=passed, stage=stage, error=failure)
            write_report(work / 'reports/test-result.json', outcome)
            for path in work.glob('*.log'):
                (work / 'reports' / path.name).write_text(redact(path.read_bytes()), encoding='utf-8')
            for path in [work / 'result.json', *sorted((work / 'restore').glob('*/verification.json'))]:
                if path.is_file():
                    name = 'result.json' if path.parent == work else 'restore-' + path.parent.name + '.json'
                    write_report(work / 'reports' / name, json.loads(path.read_text(encoding='utf-8')))
        except (OSError, ValueError, RuntimeError) as error:
            report_error = error
            print('REPORT_ERROR: ' + redact(str(error)), file=sys.stderr)
        if owner:
            finish_ci(owner, work, active_failure)
        else:
            cleanup_errors = []
            for project, project_env in ((target, target_env), (compose, env)):
                if project:
                    try:
                        pg.command(project + ["stop", "db"], env=project_env)
                    except (RuntimeError, OSError, subprocess.TimeoutExpired) as error:
                        cleanup_errors.append(redact(str(error)))
            if original_before and pg.inspect_container(original_before["container_id"]) != original_before:
                raise RuntimeError("Development DB state changed during verification.")
            if cleanup_errors and active_failure is None:
                raise RuntimeError('; '.join(cleanup_errors))
            print('Local test DBs stopped; containers, networks and data retained', flush=True)
        if report_error is not None and active_failure is None:
            raise RuntimeError('Test report collection failed.') from report_error



if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, ValueError, subprocess.TimeoutExpired) as error:
        print(f"ERROR: {redact(str(error))}", file=sys.stderr)
        sys.exit(1)

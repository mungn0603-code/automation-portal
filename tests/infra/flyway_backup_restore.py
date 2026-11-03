"""Verify unchanged Spring Boot/Flyway and backups in isolated WSL/Linux.

Requires Docker, Python 3 and eclipse-temurin:21-jdk. Keeps test data and logs.
Never starts, stops, migrates or recreates the development Compose project.
With --ci, never even queries the development project or loads its .env.
"""
import argparse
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

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("pgops", ROOT / "ops/postgres.py")
pg = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pg)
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


def diagnostics(compose, env, label):
    """Only explicit test projects; never dump Compose config or container env."""
    print(f"DIAGNOSTICS: {label}", file=sys.stderr, flush=True)
    for args in (["ps", "--all"], ["logs", "--no-color", "--tail", "100", "db"]):
        try:
            result = subprocess.run(compose + args, env=env, cwd=ROOT,
                                    capture_output=True, timeout=30)
            print(redact(result.stdout + result.stderr), file=sys.stderr, flush=True)
        except (OSError, subprocess.TimeoutExpired) as error:
            print(redact(str(error)), file=sys.stderr, flush=True)


def clean_env():
    env = dict(os.environ)
    for key in list(env):
        if key.startswith(("COMPOSE_", "POSTGRES_", "SPRING_", "PG")):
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
    return TABLES + (['seed_records'] if any(version_key(r['version']) == (2,) for r in manifest) else [])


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
    return dict(counts=counts, flyway=history, seed_records=seed)


def validate_fixture(state):
    expected = {table: (2 if table == 'task_action_logs' else 1) for table in TABLES}
    seed = []
    if 'seed_records' in state['counts']:
        expected['seed_records'] = 3
        seed = [dict(table_name=table,row_id=1) for table in ('courses','tasks','users')]
    if state['counts'] != expected or state['seed_records'] != seed:
        raise RuntimeError('Unexpected fixture row counts or seed_records payload.')


def verify_v2_constraints(compose, env, work, manifest):
    if any(version_key(row['version']) == (2,) for row in manifest):
        with (ROOT / 'tests/infra/flyway-v2-constraints.sql').open('rb') as stream:
            sql(compose, env, stream)
        print('V2_CONSTRAINTS_OK: exact SQLSTATE and constraint names; positive roles allowed', flush=True)


def boot(compose, env, work, label, database, user, password):
    container = pg.command(compose + ["ps", "-q", "db"], env=env).decode().strip()
    networks = json.loads(pg.command(["docker", "inspect", "--format",
                                     "{{json .NetworkSettings.Networks}}", container]))
    run_env = dict(env)
    run_env.update(SPRING_DATASOURCE_URL=f"jdbc:postgresql://db:5432/{database}",
                   SPRING_DATASOURCE_USERNAME=user, SPRING_DATASOURCE_PASSWORD=password,
                   GRADLE_USER_HOME="/cache")
    cache = (work / "gradle-cache-path.txt").read_text(encoding="utf-8")
    name = "ax-flyway-app-" + work.name[:12] + "-" + label
    args = ["docker", "run", "--rm", "--name", name, "--network", next(iter(networks)),
            "--mount", f"type=bind,source={work / 'api'},target=/app",
            "--mount", f"type=bind,source={cache},target=/cache", "-w", "/app"]
    for key in ("SPRING_DATASOURCE_URL", "SPRING_DATASOURCE_USERNAME",
                "SPRING_DATASOURCE_PASSWORD", "GRADLE_USER_HOME"):
        args += ["-e", key]
    args += ["eclipse-temurin:21-jdk", "bash", "./gradlew", "--no-daemon",
             "--console=plain", "--stacktrace", "bootRun",
             "--args=--spring.main.web-application-type=none"]
    print(f"BOOT_START: {label}", flush=True)
    try:
        try:
            result = subprocess.run(args, env=run_env, cwd=ROOT, capture_output=True, timeout=900)
        except subprocess.TimeoutExpired as error:
            log = redact((error.stdout or b"") + (error.stderr or b""))
            (work / f"{label}.log").write_text(log, encoding="utf-8")
            raise RuntimeError(f"{label} timed out after 900 seconds") from error
    finally:
        # Also stop this exact test application on timeout; --rm removes it.
        subprocess.run(["docker", "stop", "--time", "10", name],
                       capture_output=True, timeout=45)
    log = redact(result.stdout + result.stderr)
    (work / f"{label}.log").write_text(log, encoding="utf-8")
    if result.returncode:
        raise RuntimeError(f"{label} failed; sanitized log: {work / (label + '.log')}\n"
                           + "\n".join(log.splitlines()[-18:]))
    print(f"BOOT_OK: {label}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--test-root", type=Path, default=Path(tempfile.gettempdir()) / "ax-flyway-tests")
    parser.add_argument("--gradle-cache", type=Path,
                        help="Optional external/ignored Gradle cache for repeated runs")
    parser.add_argument("--ci", action="store_true",
                        help="No development DB/.env access; storage must be outside the repository")
    args = parser.parse_args()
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
    try:
        pg.command(compose + ["config", "--quiet"], env=env)
        pg.command(compose + ["up", "-d", "--wait", "--wait-timeout", "120", "db"], env=env)
        boot(compose, env, work, "migrate", env["POSTGRES_DB"], env["POSTGRES_USER"], password)
        history, manifest = migration_history(compose, env, work)
        print('MIGRATIONS_OK: ' + json.dumps(history), flush=True)
        with (ROOT / "tests/infra/flyway-backup-fixture.sql").open("rb") as stream:
            sql(compose, env, stream)
        before = snapshot(compose, env, work)
        validate_fixture(before)
        verify_v2_constraints(compose, env, work, manifest)
        if snapshot(compose, env, work) != before:
            raise RuntimeError('Constraint checks changed fixture data or Flyway history.')
        print("FIXTURE_OK: " + json.dumps(before, sort_keys=True), flush=True)
        boot(compose, env, work, "restart", env["POSTGRES_DB"], env["POSTGRES_USER"], password)
        if snapshot(compose, env, work) != before:
            raise RuntimeError("Repeated Spring Boot startup changed history or counts.")
        archive = work / "flyway-fixture.dump"
        pg.dump_db(compose, archive, env)
        metadata = {"format": "postgres-custom", "image": "postgres:17",
                    "archive_sha256": pg.sha256(archive), **pg.fingerprints(compose, archive, env)}
        pg.write_json(Path(str(archive) + ".json"), metadata)
        pg.verify(archive, work / "restore")
        restored_work = next((work / "restore").iterdir())
        verification = json.loads((restored_work / "verification.json").read_text())
        target_env = clean_env()
        credentials = dict(line.split("=", 1) for line in
                           (restored_work / "restore.env").read_text().splitlines())
        target_env.update(credentials)
        target = ["docker", "compose", "-p", verification["project"], "--env-file",
                  str(restored_work / "restore.env"), "-f", str(ROOT / "compose.yaml"),
                  "-f", str(ROOT / "infra/compose/ci.yaml"), "-f", str(restored_work / "startup.yaml")]
        pg.command(target + ["up", "-d", "--wait", "--wait-timeout", "120", "db"], env=target_env)
        if snapshot(target, target_env, work) != before:
            raise RuntimeError("Restored table counts or Flyway history differ.")
        boot(target, target_env, work, "restored-startup", credentials["POSTGRES_DB"],
             credentials["POSTGRES_USER"], credentials["POSTGRES_PASSWORD"])
        if snapshot(target, target_env, work) != before:
            raise RuntimeError("Restored startup changed history or counts.")
        next_id = query(target, target_env, "INSERT INTO businesses(name) VALUES "
                        "('infra-sequence-check') RETURNING id;", work).splitlines()[0]
        if next_id != "2":
            raise RuntimeError("Restored identity sequence did not continue at 2.")
        pg.write_json(work / "result.json", {"passed": True, "snapshot": before,
                      "restored_next_business_id": next_id, "archive": str(archive),
                      "verification": verification})
        print("PASS: source-matched Flyway history, 15-table fixture + optional seed_records, restart, backup/restore, persistence, restored startup, identity", flush=True)
    except BaseException:
        diagnostics(compose, env, "migration/fixture DB")
        for folder in sorted((work / "restore").glob("*")):
            if (folder / "restore.env").is_file() and (folder / "startup.yaml").is_file():
                failed_restore = ["docker", "compose", "-p", "automation-portal-restore-" + folder.name[:12],
                                  "--env-file", str(folder / "restore.env"),
                                  "-f", str(ROOT / "compose.yaml"),
                                  "-f", str(ROOT / "infra/compose/ci.yaml"),
                                  "-f", str(folder / "startup.yaml")]
                diagnostics(failed_restore, clean_env(), "restore DB")
        for path in sorted(work.glob("*.log")):
            print(f"APPLICATION_LOG: {path.name}", file=sys.stderr)
            print("\n".join(redact(path.read_bytes()).splitlines()[-200:]),
                  file=sys.stderr, flush=True)
        raise
    finally:
        cleanup_errors = []
        for project, project_env in ((target, target_env), (compose, env)):
            if project:
                try:
                    pg.command(project + ["stop", "db"], env=project_env)
                except (RuntimeError, OSError, subprocess.TimeoutExpired) as error:
                    cleanup_errors.append(redact(str(error)))
        if original_before and pg.inspect_container(original_before["container_id"]) != original_before:
            raise RuntimeError("Development DB state changed during verification.")
        if cleanup_errors:
            message = "; ".join(cleanup_errors)
            print("CLEANUP_ERROR: " + message, file=sys.stderr, flush=True)
            if sys.exc_info()[0] is None:
                raise RuntimeError(message)
        else:
            status = "DEVELOPMENT_DB_NOT_ACCESSED" if args.ci else "DEVELOPMENT_DB_UNCHANGED"
            print(status + "; test DBs stopped, data retained", flush=True)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, ValueError, subprocess.TimeoutExpired) as error:
        print(f"ERROR: {redact(str(error))}", file=sys.stderr)
        sys.exit(1)

"""D03 isolated integration test. No development DB/.env access.

Creates two fresh PostgreSQL containers, runs unchanged Spring Boot/Flyway,
tests real NLP logins, dumps/restores data, then reapplies roles and ACLs.
All containers and data are retained; only this run's containers are stopped.
"""
import argparse
import importlib.util
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import uuid

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("d03_base", Path(__file__).with_name("flyway_backup_restore.py"))
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)
pg = base.pg
tool_spec = importlib.util.spec_from_file_location("nlp_policy", ROOT / "ops/nlp_permissions.py")
permissions = importlib.util.module_from_spec(tool_spec)
tool_spec.loader.exec_module(permissions)
SQL_DIR = Path(__file__).with_name("sql")


def secret():
    value = secrets.token_hex(32)
    pg.PRIVATE_VALUES.append(value)
    return value


def outside_repository(path):
    path = path.resolve()
    if path.is_relative_to(ROOT):
        raise RuntimeError("D03 storage must be outside the repository.")
    return path


def require_sqlstate(result, expected):
    states = re.findall(rb"(?:ERROR|FATAL):\s+([A-Z0-9]{5}):", result.stderr)
    if result.returncode == 0 or states != [expected.encode()]:
        raise RuntimeError(f"Expected SQLSTATE {expected}; got {states!r}, exit={result.returncode}")


def denial_block(name, statement):
    statement = statement.replace("'", "''")
    return f"""DO $denial$
DECLARE state text;
BEGIN
  BEGIN
    EXECUTE '{statement}';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS state = RETURNED_SQLSTATE;
  END;
  IF state IS DISTINCT FROM '42501' THEN
    RAISE EXCEPTION 'D03 {name}: expected 42501, got %', coalesce(state, 'success');
  END IF;
  RAISE NOTICE 'D03_DENY_OK {name} %', state;
END $denial$;
"""


class Target:
    def __init__(self, work, label):
        self.work = work / label
        self.work.mkdir()
        self.data = self.work / "data"
        self.data.mkdir()
        self.project = "ax-d03-" + work.name[:12] + "-" + label
        self.env = base.clean_env()
        self.env.update(POSTGRES_DB="automation_portal_flyway_test" if label == "source" else "d03_restore_test",
                        POSTGRES_USER="automation_portal" if label == "source" else "d03_restore_admin",
                        POSTGRES_PASSWORD=secret(), POSTGRES_DATA_DIR=str(self.data))
        self.envfile = self.work / "test.env"
        with pg.exclusive_file(self.envfile) as stream:
            stream.write("".join(f"{k}={v}\n" for k, v in self.env.items()
                                 if k.startswith("POSTGRES_")).encode())
        self.compose = ["docker", "compose", "-p", self.project, "--env-file", str(self.envfile),
                        "-f", str(ROOT / "compose.yaml"), "-f", str(ROOT / "infra/compose/ci.yaml")]
        self.started = False

    def start(self, recreate=False):
        pg.command(self.compose + ["config", "--quiet"], env=self.env)
        self.started = True
        args = ["up", "-d", "--wait", "--wait-timeout", "120", "db"]
        if recreate:
            args.insert(1, "--force-recreate")
        pg.command(self.compose + args, env=self.env)
        container = pg.command(self.compose + ["ps", "-q", "db"], env=self.env).decode().strip()
        state = pg.inspect_container(container)
        label = pg.command(["docker", "inspect", "--format",
                            '{{index .Config.Labels "com.docker.compose.project"}}', container]).decode().strip()
        ports = pg.command(["docker", "inspect", "--format", "{{json .HostConfig.PortBindings}}", container])
        if label != self.project or Path(state["bind_source"]).resolve() != self.data.resolve() or json.loads(ports):
            raise RuntimeError("D03 container isolation check failed.")
        return state

    def run_sql(self, statement, *, nlp_password=None, check=True):
        env = dict(self.env)
        args = self.compose + ["exec", "-T"]
        if nlp_password is not None:
            env["D03_LOGIN_PASSWORD"] = nlp_password
            args += ["-e", "D03_LOGIN_PASSWORD"]
            shell = 'export PGPASSWORD="$D03_LOGIN_PASSWORD"; exec psql -h db -U d03_nlp -d "$POSTGRES_DB" -X -qAt -v ON_ERROR_STOP=1 -v VERBOSITY=verbose'
        else:
            shell = 'export PGPASSWORD="$POSTGRES_PASSWORD"; exec psql -h db -U "$POSTGRES_USER" -d "$POSTGRES_DB" -X -qAt -v ON_ERROR_STOP=1 -v VERBOSITY=verbose'
        result = subprocess.run(args + ["db", "sh", "-c", shell], env=env, cwd=ROOT,
                                input=statement.encode(), capture_output=True, timeout=120)
        if check and result.returncode:
            raise RuntimeError(base.redact(result.stderr))
        return result

    def text(self, statement):
        return self.run_sql(statement).stdout.decode().strip()

    def public_state(self):
        # Capture full ACLs/owners, not just PUBLIC entries, on business objects.
        return self.text("""SELECT json_build_object(
          'database_public_acl', (SELECT json_agg(json_build_array(a.privilege_type,a.is_grantable)
                                    ORDER BY a.privilege_type)
             FROM pg_database d CROSS JOIN LATERAL
               aclexplode(coalesce(d.datacl,acldefault('d',d.datdba))) a
             WHERE d.datname=current_database() AND a.grantee=0),
          'schema', (SELECT json_build_array(pg_get_userbyid(nspowner),nspacl::text)
                     FROM pg_namespace WHERE nspname='public'),
          'objects', (SELECT json_agg(x ORDER BY name) FROM
            (SELECT c.relname AS name,c.relkind,pg_get_userbyid(c.relowner) AS owner,c.relacl::text
             FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public') x),
          'functions', (SELECT json_agg(x ORDER BY name) FROM
            (SELECT p.oid::regprocedure::text AS name,p.proacl::text FROM pg_proc p
             JOIN pg_namespace n ON n.oid=p.pronamespace WHERE n.nspname='public') x)
        );""")

    def policy(self, tables):
        return permissions.config(self.env['POSTGRES_DB'],self.env['POSTGRES_USER'],'automation_portal',
                                  'd03_nlp','d03_nlp_owner',tables,grant_future=True)

    def apply(self, password, tables=("permission_probe","future_probe")):
        before = self.public_state()
        self.run_sql((SQL_DIR / "d03-role-schema.sql").read_text(encoding="utf-8"))
        report = permissions.execute(self.compose,self.policy(tables),apply=True,password=password,
                                     allow_public_usage_revoke=True,env=self.env)
        if preserved_public_objects(self.public_state()) != preserved_public_objects(before):
            raise RuntimeError("D03 policy changed database PUBLIC privileges/business ownership.")
        if not report['public_usage_revoked'] or not report['backend_public_usage']:
            raise RuntimeError("Management policy did not preserve backend/public isolation.")
        return report

    def stop(self):
        if self.started:
            pg.command(self.compose + ["stop", "--timeout", "10", "db"], env=self.env)


def preserved_public_objects(value):
    value=json.loads(value)
    value['schema']=value['schema'][0]
    return value


def permission_checks(target, password, work, phase):
    # Admin reads all real V1 objects first. Missing objects abort before denials.
    business = base.snapshot(target.compose, target.env, work)
    manifest = base.migration_manifest(work / 'api/src/main/resources/db/migration')
    if set(business['counts']) != set(base.expected_tables(manifest)):
        raise RuntimeError('Business table precondition failed.')
    base.validate_fixture(business)
    objects = target.text("SELECT to_regclass('nlp.permission_probe'),to_regclass('nlp.future_probe'),"
                          "to_regclass('nlp.permission_probe_id_seq');")
    if objects != "nlp.permission_probe|nlp.future_probe|nlp.permission_probe_id_seq":
        raise RuntimeError("NLP fixture precondition failed.")
    if target.text("SELECT EXISTS(SELECT FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace "
                   "WHERE n.nspname='public' AND c.relname='businesses_id_seq' AND c.relkind='S');") != 't':
        raise RuntimeError("Business sequence precondition failed; denial cannot prove a missing object exists.")
    unsafe = target.text("""SELECT count(*) FROM pg_roles r WHERE rolname='d03_nlp'
       AND (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls
            OR NOT rolcanlogin OR rolinherit OR EXISTS(SELECT FROM pg_auth_members WHERE member=r.oid));""")
    owners = target.text("""SELECT count(*) FROM pg_class c JOIN pg_roles r ON r.oid=c.relowner
                            WHERE r.rolname='d03_nlp';""")
    if unsafe != "0" or owners != "0":
        raise RuntimeError("NLP runtime role has unexpected power or object ownership.")
    original_acl = target.public_state()
    statements = []
    for table in list(business["counts"]) + ["flyway_schema_history"]:
        statements += [("read_" + table, f'SELECT * FROM public."{table}" LIMIT 0'),
                       ("delete_" + table, f'DELETE FROM public."{table}" WHERE false')]
    statements += [
        ("insert_business", "INSERT INTO public.businesses(name) VALUES ('d03-must-not-persist')"),
        ("update_task", "UPDATE public.tasks SET status=status WHERE false"),
        ("business_sequence", "SELECT nextval('public.businesses_id_seq')"),
        ("nlp_create", "CREATE TABLE nlp.forbidden(id int)"),
        ("schema_create", "CREATE SCHEMA d03_forbidden"),
        ("public_create", "CREATE TABLE public.d03_forbidden(id int)"),
        ("nlp_alter", "ALTER TABLE nlp.permission_probe ADD forbidden int"),
        ("nlp_drop", "DROP TABLE nlp.permission_probe"),
        ("nlp_truncate", "TRUNCATE nlp.permission_probe"),
        ("sequence_setval", "SELECT setval('nlp.permission_probe_id_seq',9000)"),
        ("owner_role", "SET ROLE d03_nlp_owner"),
        ("admin_role", f"SET ROLE {target.env['POSTGRES_USER']}"),
        ("role_create", "CREATE ROLE d03_forbidden"),
    ]
    denial_sql = "BEGIN;\n" + "\n".join(denial_block(*item) for item in statements) + "ROLLBACK;\n"
    result = target.run_sql(denial_sql, nlp_password=password)
    denied = re.findall(rb"D03_DENY_OK ([a-z_]+) ([A-Z0-9]{5})", result.stderr)
    expected = [(name.encode(), b"42501") for name, _ in statements]
    if denied != expected:
        raise RuntimeError("Permission-denial results were incomplete or had the wrong SQLSTATE.")
    # Negative control: 42P01 must never count as a permission denial.
    schema_denied = target.run_sql("SELECT * FROM public.tasks LIMIT 0;",nlp_password=password,check=False)
    require_sqlstate(schema_denied,"42501")
    if b'permission denied for schema public' not in schema_denied.stderr:
        raise RuntimeError("Expected the public schema boundary itself to reject access.")
    missing = target.run_sql("SELECT * FROM nlp.d03_missing_object;", nlp_password=password, check=False)
    require_sqlstate(missing, "42P01")
    try:
        require_sqlstate(missing, "42501")
    except RuntimeError:
        pass
    else:
        raise RuntimeError("Missing object incorrectly passed as permission denied.")
    positive = """SELECT json_build_object('role',current_user,
      'public_usage',has_schema_privilege(current_user,'public','USAGE'),
      'temporary',has_database_privilege(current_user,current_database(),'TEMP'),
      'nlp_create',has_schema_privilege(current_user,'nlp','CREATE'));
BEGIN;
INSERT INTO nlp.permission_probe(body) VALUES ('crud-test') RETURNING json_build_object('insert_id',id);
UPDATE nlp.permission_probe SET body='updated' WHERE body='crud-test' RETURNING json_build_object('updated',body);
DELETE FROM nlp.permission_probe WHERE body='updated' RETURNING json_build_object('deleted',body);
SELECT json_build_object('probe_count',count(*)) FROM nlp.permission_probe;
INSERT INTO nlp.future_probe(body) VALUES ('future-test');
UPDATE nlp.future_probe SET body='future-updated' WHERE body='future-test';
DELETE FROM nlp.future_probe WHERE body='future-updated';
SELECT json_build_object('future_count',count(*)) FROM nlp.future_probe;
CREATE TEMP TABLE d03_temp_probe(id int);
ROLLBACK;
"""
    output = target.run_sql(positive, nlp_password=password).stdout.decode()
    rows = [json.loads(line) for line in output.splitlines() if line.strip()]
    facts = rows[0]
    if facts != {"role": "d03_nlp", "public_usage": False, "temporary": True, "nlp_create": False}:
        raise RuntimeError("Unexpected effective schema/temporary privileges.")
    if rows[2:] != [{"updated": "updated"}, {"deleted": "updated"}, {"probe_count": 1}, {"future_count": 1}]:
        raise RuntimeError("NLP CRUD verification failed.")
    if target.public_state() != original_acl or base.snapshot(target.compose, target.env, work) != business:
        raise RuntimeError("Permission checks changed business data or public permissions.")
    report = {"phase": phase, "denied_sqlstate_42501": len(denied), "missing_control": "42P01",
              "public_schema_sqlstate":"42501", "facts": facts, "next_nlp_id": rows[1]["insert_id"], "business": business}
    pg.write_json(work / f"{phase}.json", report)
    print(f"PERMISSIONS_OK: {phase}; {len(denied)} denials=42501; missing object=42P01; NLP CRUD allowed", flush=True)
    return report


def dump(target, path):
    pg.dump_db(target.compose, path, target.env)
    return pg.fingerprints(target.compose, path, target.env)


def recreate(target, work, phase):
    before = pg.command(target.compose + ["ps", "-q", "db"], env=target.env).decode().strip()
    snapshot_file = work / f"{phase}-before.dump"
    before_hashes = dump(target, snapshot_file)
    public = target.public_state()
    state = target.start(recreate=True)
    if state["container_id"] == before or target.public_state() != public:
        raise RuntimeError("Container recreation or public ACL persistence failed.")
    after_hashes = dump(target, work / f"{phase}-after.dump")
    if after_hashes != before_hashes:
        raise RuntimeError("Data/schema changed after container recreation.")
    print(f"PERSISTENCE_OK: {phase}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--test-root", type=Path, default=Path(tempfile.gettempdir()) / "ax-d03-tests")
    parser.add_argument("--gradle-cache", type=Path)
    args = parser.parse_args()
    if os.name != "posix":
        raise RuntimeError("Use WSL/Linux with Linux filesystem test storage.")
    os.umask(0o077)
    root = outside_repository(args.test_root)
    cache = outside_repository(args.gradle_cache) if args.gradle_cache else None
    work = pg.storage_dir(root) / uuid.uuid4().hex
    work.mkdir()
    print(f"D03_TEST_DIRECTORY: {work}", flush=True)
    shutil.copytree(ROOT / "apps/api", work / "api",
                    ignore=shutil.ignore_patterns("build", ".gradle", ".env", ".env.*"))
    cache = pg.storage_dir(cache or work / "gradle")
    (work / "gradle-cache-path.txt").write_text(str(cache), encoding="utf-8")
    source = Target(work, "source")
    restored = Target(work, "restore")
    source_password, restored_password, unused_password, backend_password = secret(), secret(), secret(), secret()
    pg.write_json(work / "credentials.json", {"source_nlp": source_password, "restored_nlp": restored_password})
    reports = []
    try:
        source.start()
        base.boot(source.compose, source.env, work, "migrate", source.env["POSTGRES_DB"],
                  source.env["POSTGRES_USER"], source.env["POSTGRES_PASSWORD"])
        source.run_sql((ROOT / "tests/infra/flyway-backup-fixture.sql").read_text(encoding="utf-8"))
        manifest = base.migration_manifest(work / 'api/src/main/resources/db/migration')
        base.verify_v2_constraints(source.compose, source.env, work, manifest)
        original_public = source.public_state()
        planned=permissions.execute(source.compose,source.policy(()),env=source.env)
        if planned['mode'] != 'plan' or source.public_state() != original_public:
            raise RuntimeError("Read-only plan changed the source or was not read-only.")
        source.apply(source_password,tables=())
        source.run_sql((SQL_DIR / "d03-fixture.sql").read_text(encoding="utf-8"))
        # No second apply before this check: future table grants must come from default ACLs.
        reports.append(permission_checks(source, source_password, work, "source"))
        source.apply(unused_password)
        wrong = source.run_sql("SELECT 1;", nlp_password=unused_password, check=False)
        if wrong.returncode == 0 or b"password authentication failed" not in wrong.stderr:
            raise RuntimeError("Policy reapplication unexpectedly changed the existing password.")
        source.run_sql("SELECT 1;", nlp_password=source_password)
        base.boot(source.compose, source.env, work, "source-policy-startup", source.env["POSTGRES_DB"],
                  source.env["POSTGRES_USER"], source.env["POSTGRES_PASSWORD"])
        recreate(source, work, "source-recreated")
        reports.append(permission_checks(source, source_password, work, "source-recreated"))
        if preserved_public_objects(source.public_state()) != preserved_public_objects(original_public):
            raise RuntimeError("Source business ACL/ownership baseline changed.")
        archive = work / "d03.dump"
        hashes = dump(source, archive)
        checksum = pg.sha256(archive)
        pg.write_json(work / "d03.dump.json", {"archive_sha256": checksum, **hashes})
        restored.start()
        if restored.text("SELECT count(*) FROM pg_roles WHERE rolname LIKE 'd03_nlp%';") != "0":
            raise RuntimeError("Restore target was not a fresh cluster.")
        if pg.sha256(archive) != checksum:
            raise RuntimeError("Archive checksum mismatch.")
        with archive.open("rb") as stream:
            pg.exec_db(restored.compose, ["sh", "-c", '''
export PGPASSWORD="$POSTGRES_PASSWORD"
exec pg_restore -h db -U "$POSTGRES_USER" -d "$POSTGRES_DB" --exit-on-error --no-owner --no-privileges
'''], env=restored.env, input_file=stream)
        if dump(restored, work / "restored.dump") != hashes:
            raise RuntimeError("Restored schema/data fingerprints differ.")
        if restored.text("SELECT count(*) FROM pg_roles WHERE rolname LIKE 'd03_nlp%';") != "0":
            raise RuntimeError("Unexpected NLP roles before explicit re-provisioning.")
        # Fresh backend fixture account, deliberately NON-superuser.
        restored.run_sql("CREATE ROLE automation_portal LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE "
                         "NOREPLICATION NOBYPASSRLS PASSWORD " + permissions.literal(backend_password) + ";\n"
                         "GRANT CONNECT ON DATABASE d03_restore_test TO automation_portal;\n"
                         "GRANT CREATE ON SCHEMA public TO automation_portal;\n"
                         "GRANT SELECT,INSERT,UPDATE,DELETE ON ALL TABLES IN SCHEMA public TO automation_portal;\n"
                         "GRANT USAGE ON ALL SEQUENCES IN SCHEMA public TO automation_portal;\n")
        restored_public = restored.public_state()
        restored.apply(restored_password)
        old_login = restored.run_sql("SELECT 1;", nlp_password=source_password, check=False)
        if old_login.returncode == 0 or b"password authentication failed" not in old_login.stderr:
            raise RuntimeError("Restore did not use an independently provisioned password.")
        reports.append(permission_checks(restored, restored_password, work, "restored"))
        expected_id = reports[-2]["next_nlp_id"] + 1
        if reports[-1]["next_nlp_id"] != expected_id:
            raise RuntimeError("Restored NLP identity sequence did not continue from the archive.")
        restored.apply(unused_password)
        restored.run_sql("SELECT 1;", nlp_password=restored_password)
        base.boot(restored.compose, restored.env, work, "restored-startup", restored.env["POSTGRES_DB"],
                  'automation_portal', backend_password)
        recreate(restored, work, "restored-recreated")
        reports.append(permission_checks(restored, restored_password, work, "restored-recreated"))
        if preserved_public_objects(restored.public_state()) != preserved_public_objects(restored_public):
            raise RuntimeError("Restored business ACL/ownership baseline changed.")
        pg.write_json(work / "result.json", {"passed": True, "phases": reports,
                      "archive_sha256": checksum, "roles_absent_before_reapply": True,
                      "public_usage_revoked": True, "public_temp_connect_unchanged":True,
                      "non_superuser_backend_flyway":True,"management_tool_tested":True,
                      "existing_password_preserved": True,
                      "source_and_restore_credentials_independent": True,
                      "archive": str(archive)})
        print("PASS: D03 public USAGE revoked, automation_portal Flyway preserved, management tool, real backup/restore + ACL reapplication", flush=True)
    except BaseException:
        for target in (source, restored):
            if target.started:
                base.diagnostics(target.compose, target.env, target.project)
        for path in work.glob("*.log"):
            print(base.redact(path.read_bytes()), file=sys.stderr)
        raise
    finally:
        errors = []
        for target in (restored, source):
            try:
                target.stop()
            except (RuntimeError, OSError, subprocess.TimeoutExpired) as error:
                errors.append(base.redact(str(error)))
        if errors:
            print("CLEANUP_ERROR: " + "; ".join(errors), file=sys.stderr)
            if sys.exc_info()[0] is None:
                raise RuntimeError("Test container cleanup failed.")
        else:
            print("D03_TEST_DBS_STOPPED: data retained; development DB never queried", flush=True)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, ValueError, subprocess.TimeoutExpired) as error:
        print("ERROR: " + base.redact(str(error)), file=sys.stderr)
        sys.exit(1)

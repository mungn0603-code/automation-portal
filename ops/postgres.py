"""PostgreSQL 17 backup and isolated restore verification; Python standard library only."""

import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import uuid


ROOT = Path(__file__).resolve().parents[1]
PRIVATE_VALUES = []


def command(args, *, env=None, input_file=None, output_file=None, timeout=300):
    result = subprocess.run(
        args, cwd=ROOT, env=env, stdin=input_file,
        stdout=output_file if output_file is not None else subprocess.PIPE,
        stderr=subprocess.PIPE, timeout=timeout,
    )
    if result.returncode:
        # Do not echo SQL/data or expanded Compose configuration on errors.
        detail = result.stderr.decode("utf-8", errors="replace").splitlines()
        useful = [line for line in detail if any(word in line.lower() for word in (
            "error", "failed", "unhealthy", "denied", "cannot", "invalid",
        ))]
        message = useful[-1] if useful else (detail[-1] if detail else "command returned no diagnostic")
        for value in PRIVATE_VALUES:
            if value:
                message = message.replace(value, "[REDACTED]")
        raise RuntimeError(f"{args[0]} failed ({result.returncode}): {message}")
    return result.stdout or b""


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def exclusive_file(path):
    # Never overwrite a previous backup. POSIX mode is 0600; Windows inherits ACLs.
    return os.fdopen(os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "wb")


def write_json(path, value):
    with exclusive_file(path) as stream:
        stream.write((json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode("utf-8"))


def storage_dir(path):
    path = path.resolve()
    try:
        relative = path.relative_to(ROOT)
    except ValueError:
        pass
    else:
        # Check a hypothetical child before writing any backup or database files.
        result = subprocess.run(
            ["git", "check-ignore", "--no-index", "-q", "--", str(relative / "probe")],
            cwd=ROOT, capture_output=True,
        )
        if result.returncode:
            raise RuntimeError("Storage inside the repository must be Git-ignored.")
    path.mkdir(parents=True, exist_ok=True)
    return path


def exec_db(compose, args, **kwargs):
    return command(compose + ["exec", "-T", "db"] + args, **kwargs)


def dump_db(compose, path, env=None):
    with exclusive_file(path) as output:
        exec_db(compose, ["sh", "-c", '''
export PGPASSWORD="$POSTGRES_PASSWORD"
exec pg_dump -h db -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
  --format=custom --no-owner --no-privileges --lock-wait-timeout=10s
'''], env=env, output_file=output)


def archive_sql(compose, archive, section, env=None):
    with archive.open("rb") as source:
        return exec_db(
            compose, ["pg_restore", "--file=-", "--no-owner", "--no-privileges", section],
            env=env, input_file=source,
        )


def sql_fingerprint(content):
    """Compare dump sections without timestamps, owner comments or restrict nonces.

    Preserve COPY payload verbatim, including rows starting with comment characters.
    Section order can change after restoring objects with new internal OIDs.
    """
    sections = {"preamble": hashlib.sha256()}
    current = sections["preamble"]
    copying = False
    for line in content.splitlines(keepends=True):
        if copying:
            current.update(line)
            if line.rstrip(b"\r\n") == b"\\.":
                copying = False
            continue
        header = re.match(rb"-- (?:Data for )?Name: (.*?); Type: (.*?); Schema: (.*?); Owner: .*", line)
        if header:
            key = b"|".join(header.groups()).decode("utf-8", errors="replace")
            current = sections.setdefault(key, hashlib.sha256())
            continue
        if not line.strip() or line.startswith((b"--", b"\\restrict ", b"\\unrestrict ")):
            continue
        # PostgreSQL may distribute a varchar[] -> text[] cast over literal
        # elements when re-parsing a restored CHECK. Canonicalize only that
        # specific equivalent representation, never arbitrary SQL or COPY rows.
        if line.lstrip().startswith(b"CONSTRAINT ") and b" CHECK (" in line:
            literal = rb"'(?:[^']|'')*'::character varying"
            array_cast = rb"ANY \(\(ARRAY\[((?:" + literal + rb")(?:, " + literal + rb")*)\]\)::text\[\]\)"
            line = re.sub(array_cast, lambda match: b"ANY (ARRAY[" + b", ".join(
                b"(" + item.group() + b")::text" for item in re.finditer(literal, match[1])
            ) + b"])", line)
        current.update(line)
        copying = line.startswith(b"COPY ") and line.rstrip().endswith(b" FROM stdin;")
    hashes = {key: value.hexdigest() for key, value in sections.items()}
    return hashlib.sha256(json.dumps(hashes, sort_keys=True).encode()).hexdigest()


def fingerprints(compose, archive, env=None):
    return {
        "schema_sha256": sql_fingerprint(archive_sql(compose, archive, "--schema-only", env)),
        "data_sha256": sql_fingerprint(archive_sql(compose, archive, "--data-only", env)),
    }


def inspect_container(container_id):
    mounts = json.loads(command(["docker", "inspect", "--format", "{{json .Mounts}}", container_id]))
    bind = next((m for m in mounts if m["Destination"] == "/var/lib/postgresql/data"), None)
    if not bind or bind["Type"] != "bind":
        raise RuntimeError("Expected PostgreSQL 17 host bind mount was not found.")
    state = command([
        "docker", "inspect", "--format",
        "{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{end}}", container_id,
    ]).decode().strip()
    if state != "running healthy":
        raise RuntimeError("Database must already be running and healthy; source is not started automatically.")
    return {"container_id": container_id, "bind_source": bind["Source"], "state": state}


def backup(output_dir):
    compose = ["docker", "compose", "--file", str(ROOT / "compose.yaml")]
    command(compose + ["config", "--quiet"])
    model = json.loads(command(compose + ["config", "--format", "json"]))
    config = model["services"]["db"]
    PRIVATE_VALUES.append(str(config["environment"].get("POSTGRES_PASSWORD", "")))
    if config["image"] != "postgres:17":
        raise RuntimeError("This runbook requires the existing postgres:17 service.")
    container_id = command(compose + ["ps", "--quiet", "db"]).decode().strip()
    if not container_id:
        raise RuntimeError("Source db is not running; it will not be started or replaced automatically.")
    source_state = inspect_container(container_id)
    actual_database = exec_db(compose, ["printenv", "POSTGRES_DB"]).decode().strip()
    mount = next(m for m in config["volumes"] if m["target"] == "/var/lib/postgresql/data")
    host_path = Path(mount["source"])
    version_check = "host file"
    try:
        version = (host_path / "PG_VERSION").read_text().strip()
    except PermissionError:
        # WSL users may not own PostgreSQL's 0700 folder. Preserve its permissions.
        version = exec_db(compose, ["cat", "/var/lib/postgresql/data/PG_VERSION"]).decode().strip()
        version_check = "same bind-mounted file via container; host permission unchanged"
    if version != "17":
        raise RuntimeError("Host data folder does not identify PostgreSQL 17.")
    output_dir = storage_dir(output_dir)
    stamp = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    archive = output_dir / f"postgres_{stamp}_{uuid.uuid4().hex[:8]}.dump"
    dump_db(compose, archive)
    with archive.open("rb") as stream:
        listing = exec_db(compose, ["pg_restore", "--list"], input_file=stream)
    metadata = {
        "format": "postgres-custom", "created_at_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "source_database": actual_database, "image": "postgres:17",
        "archive_sha256": sha256(archive), "archive_bytes": archive.stat().st_size,
        "archive_entries": sum(bool(line.strip()) and not line.startswith(b";") for line in listing.splitlines()),
        "source_state": source_state, "host_pg_version": "17", "version_check": version_check,
        **fingerprints(compose, archive),
    }
    write_json(Path(str(archive) + ".json"), metadata)
    print(f"BACKUP_OK: {archive}", flush=True)
    print(f"ARCHIVE_OK: {metadata['archive_bytes']} bytes; SHA256={metadata['archive_sha256']}", flush=True)
    return archive, metadata


def verify(archive, test_root, *, register_project=None):
    """Verify an isolated restore; optional callback returns Compose args before startup.

    register_project(compose=..., env=..., data_dir=...) may append an ownership
    overlay. Without it, the historical stop-and-retain behavior is unchanged.
    """
    archive = archive.resolve()
    metadata = json.loads(Path(str(archive) + ".json").read_text(encoding="utf-8"))
    if metadata.get("format") != "postgres-custom" or metadata.get("image") != "postgres:17":
        raise RuntimeError("Unrecognized backup metadata.")
    if sha256(archive) != metadata["archive_sha256"]:
        raise RuntimeError("Backup checksum mismatch; no test database was started.")
    work = storage_dir(test_root) / uuid.uuid4().hex
    work.mkdir()
    data_dir = work / "data"
    data_dir.mkdir()
    password = secrets.token_hex(32)
    PRIVATE_VALUES.append(password)
    project = "automation-portal-restore-" + work.name[:12]
    env = dict(os.environ)
    for key in ("COMPOSE_ENV_FILES", "COMPOSE_FILE", "COMPOSE_PROFILES", "COMPOSE_PROJECT_NAME"):
        env.pop(key, None)
    env.update({"COMPOSE_DISABLE_ENV_FILE": "1", "POSTGRES_DB": "automation_portal_restore_test",
                "POSTGRES_USER": "automation_portal_restore", "POSTGRES_PASSWORD": password,
                "POSTGRES_DATA_DIR": data_dir.as_posix()})
    env_file = work / "restore.env"
    with exclusive_file(env_file) as stream:
        stream.write("".join(f"{key}={env[key]}\n" for key in (
            "POSTGRES_DB", "POSTGRES_USER", "POSTGRES_PASSWORD", "POSTGRES_DATA_DIR",
        )).encode())
    # Allow slower initial filesystem setup on Desktop bind mounts; source/CI settings stay unchanged.
    startup_file = work / "startup.yaml"
    with exclusive_file(startup_file) as stream:
        stream.write(b'services:\n  db:\n    healthcheck:\n      start_period: 120s\n      retries: 60\n')
    compose = ["docker", "compose", "--project-name", project, "--env-file", str(env_file),
               "--file", str(ROOT / "compose.yaml"), "--file", str(ROOT / "infra/compose/ci.yaml"),
               "--file", str(startup_file)]
    if register_project is not None:
        compose = register_project(compose=compose, env=env, data_dir=data_dir)
    started = False
    try:
        command(compose + ["config", "--quiet"], env=env)
        started = True
        command(compose + ["up", "-d", "--wait", "--wait-timeout", "480", "db"], env=env, timeout=600)
        before = command(compose + ["ps", "--quiet", "db"], env=env).decode().strip()
        before_state = inspect_container(before)
        # Recompute with the current canonicalization from the checksum-verified
        # original archive, so older metadata fingerprints remain compatible.
        expected_hashes = fingerprints(compose, archive, env)
        with archive.open("rb") as stream:
            exec_db(compose, ["sh", "-c", '''
export PGPASSWORD="$POSTGRES_PASSWORD"
exec pg_restore -h db -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
  --exit-on-error --no-owner --no-privileges
'''], env=env, input_file=stream)
        restored = work / "restored.dump"
        dump_db(compose, restored, env)
        restored_hashes = fingerprints(compose, restored, env)
        for key, value in restored_hashes.items():
            if value != expected_hashes[key]:
                raise RuntimeError(f"Restored {key} differs from the backup snapshot.")
        print("RESTORE_OK: isolated automation_portal_restore_test; schema and data fingerprints match", flush=True)
        command(compose + ["up", "-d", "--force-recreate", "--wait", "--wait-timeout", "480", "db"], env=env, timeout=600)
        after = command(compose + ["ps", "--quiet", "db"], env=env).decode().strip()
        after_state = inspect_container(after)
        if before == after or before_state["bind_source"] != after_state["bind_source"]:
            raise RuntimeError("Test container recreation or bind mount validation failed.")
        recreated = work / "after-recreate.dump"
        dump_db(compose, recreated, env)
        if fingerprints(compose, recreated, env) != restored_hashes:
            raise RuntimeError("Restored data changed after test container recreation.")
        print("PERSISTENCE_OK: test container recreated; bind source, schema and data preserved", flush=True)
        report = {"project": project, "database": "automation_portal_restore_test", "archive": str(archive),
                  "restore_verified": True, "recreation_verified": True, **restored_hashes,
                  "test_container_before": before, "test_container_after": after,
                  "created_at_utc": dt.datetime.now(dt.timezone.utc).isoformat()}
        write_json(work / "verification.json", report)
        print(f"VERIFICATION_REPORT: {work / 'verification.json'}", flush=True)
    finally:
        if started:
            # Retain all test data and the stopped container. Never drop databases/volumes.
            active_error = sys.exc_info()[1]
            try:
                command(compose + ["stop", "--timeout", "10", "db"], env=env)
            except (RuntimeError, OSError, subprocess.TimeoutExpired) as error:
                if register_project is None or active_error is None:
                    raise
                # CI caller owns cleanup and must retain the original restore failure.
                message = str(error)
                for value in PRIVATE_VALUES:
                    message = message.replace(value, '[REDACTED]')
                print('RESTORE_STOP_ERROR: ' + message, file=sys.stderr)
            print("TEST_DB_STOPPED: test data retained; source db not stopped or recreated", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    backup_parser = sub.add_parser("backup")
    backup_parser.add_argument("--output-dir", type=Path, default=ROOT / "infra/runtime/backups")
    backup_parser.add_argument("--verify", action="store_true")
    backup_parser.add_argument("--test-root", type=Path, default=ROOT / "infra/runtime/restore-tests")
    verify_parser = sub.add_parser("verify")
    verify_parser.add_argument("archive", type=Path)
    verify_parser.add_argument("--test-root", type=Path, default=ROOT / "infra/runtime/restore-tests")
    args = parser.parse_args()
    if args.action == "backup":
        archive, metadata = backup(args.output_dir)
        if args.verify:
            verify(archive, args.test_root)
            source_after = inspect_container(metadata["source_state"]["container_id"])
            if source_after != metadata["source_state"]:
                raise RuntimeError("Source container state changed; inspect concurrent activity.")
            print("SOURCE_PRESERVED: original container ID, bind source and healthy state unchanged", flush=True)
    else:
        verify(args.archive, args.test_root)


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, OSError, ValueError, subprocess.TimeoutExpired) as error:
        message = str(error)
        for value in PRIVATE_VALUES:
            if value:
                message = message.replace(value, "[REDACTED]")
        print(f"ERROR: {message}", file=sys.stderr)
        sys.exit(1)

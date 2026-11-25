"""PostgreSQL 17 backup and isolated restore verification; Python standard library only."""

import argparse
import contextlib
import contextvars
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import signal
import stat
import queue
import threading
import time
import tempfile
import subprocess
import sys
import uuid


ROOT = Path(__file__).resolve().parents[1]
NATIVE_PATH = type(ROOT)
POSIX_FILESYSTEM = os.name != "nt"
PRIVATE_VALUES = []


CHECKPOINT = contextvars.ContextVar("postgres_checkpoint", default=None)


def checkpoint():
    callback = CHECKPOINT.get()
    if callback is not None:
        callback()


@contextlib.contextmanager
def execution(callback):
    token = CHECKPOINT.set(callback)
    try:
        yield
    finally:
        CHECKPOINT.reset(token)


def identity(value):
    return value.st_dev, value.st_ino


@contextlib.contextmanager
def parent_handle(path):
    """Pin POSIX ancestors without following links; Windows rechecks identities.

    Same-UID directory mutation and Windows reparse races still require private,
    trusted deployment paths. This is not a filesystem sandbox.
    """
    path = NATIVE_PATH(path).absolute()
    if ".." in path.parts:
        raise ValueError("Unsafe file path.")
    snapshots = []
    fd = None
    try:
        for part in (*reversed(path.parent.parents), path.parent):
            value = part.lstat()
            if not stat.S_ISDIR(value.st_mode) or getattr(value, "st_file_attributes", 0) & 0x400:
                raise ValueError("Unsafe parent directory.")
            snapshots.append((part, identity(value)))
        if POSIX_FILESYSTEM:
            flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
            fd = os.open(path.anchor, flags)
            for part in path.parent.parts[1:]:
                following = os.open(part, flags, dir_fd=fd)
                os.close(fd)
                fd = following
            if identity(os.fstat(fd)) != snapshots[-1][1]:
                raise ValueError("Parent directory changed.")
        for part, expected in snapshots:
            if identity(part.lstat()) != expected or part.is_symlink():
                raise ValueError("Parent directory changed.")
        yield path.name, fd
        for part, expected in snapshots:
            value = part.lstat()
            if identity(value) != expected or not stat.S_ISDIR(value.st_mode) or getattr(value, "st_file_attributes", 0) & 0x400:
                raise ValueError("Parent directory changed.")
    finally:
        if fd is not None:
            os.close(fd)


@contextlib.contextmanager
def open_regular(path):
    with parent_handle(path) as (name, parent):
        flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_BINARY", 0)
        fd = os.open(name if parent is not None else path, flags, dir_fd=parent)
        with os.fdopen(fd, "rb") as stream:
            value = os.fstat(stream.fileno())
            if not stat.S_ISREG(value.st_mode) or value.st_nlink != 1:
                raise ValueError("Unsafe regular file.")
            yield stream


def _terminate_owned(process):
    # Only the process group created by _controlled_command; never shared PIDs.
    if os.name != "nt":
        try:
            os.killpg(process.pid, signal.SIGTERM)
        except ProcessLookupError:
            pass
    elif process.poll() is None:
        process.terminate()
    try:
        process.wait(timeout=2)
    except subprocess.TimeoutExpired:
        if os.name != "nt":
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
        else:
            process.kill()
        process.wait(timeout=2)
    # A direct child may have exited while a descendant still owns stdout.
    if os.name != "nt":
        try:
            os.killpg(process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass


def _controlled_command(args, *, env, input_file, output_file, timeout, stream_hash):
    checkpoint()
    # No portable process-tree termination is implemented on Windows. Existing
    # unguarded legacy commands remain compatible; controlled launches fail closed.
    if os.name == "nt" and CHECKPOINT.get() is not None:
        raise RuntimeError("Controlled child processes require POSIX process groups.")
    with tempfile.TemporaryFile() as errors:
        process = subprocess.Popen(args, cwd=ROOT, env=env, stdin=input_file,
                                   stdout=subprocess.PIPE, stderr=errors,
                                   start_new_session=os.name != "nt")
        blocks = queue.Queue(maxsize=2)
        stopped = threading.Event()
        def read_output():
            try:
                while not stopped.is_set():
                    block = process.stdout.read(1024 * 1024)
                    while not stopped.is_set():
                        try:
                            blocks.put(block, timeout=0.05)
                            break
                        except queue.Full:
                            continue
                    if not block:
                        break
            except BaseException:
                stopped.set()
        worker = threading.Thread(target=read_output, daemon=True)
        worker.start()
        deadline = time.monotonic() + timeout
        digest, size, result = hashlib.sha256(), 0, bytearray()
        try:
            while True:
                checkpoint()
                if time.monotonic() >= deadline:
                    raise subprocess.TimeoutExpired(args[0], timeout)
                try:
                    block = blocks.get(timeout=0.05)
                except queue.Empty:
                    if stopped.is_set():
                        raise RuntimeError("Child output reader failed.")
                    continue
                if not block:
                    break
                if output_file is not None:
                    output_file.write(block)
                else:
                    result.extend(block)
                if stream_hash:
                    digest.update(block)
                    size += len(block)
            process.wait(timeout=max(0.001, deadline - time.monotonic()))
            checkpoint()
            if process.returncode:
                raise RuntimeError("Controlled command failed.")
            return {"sha256": digest.hexdigest(), "bytes": size} if stream_hash else bytes(result)
        except BaseException:
            _terminate_owned(process)
            raise
        finally:
            stopped.set()
            worker.join(timeout=2)
            process.stdout.close()


def command(args, *, env=None, input_file=None, output_file=None, timeout=300, stream_hash=False):
    if stream_hash or CHECKPOINT.get() is not None:
        return _controlled_command(args, env=env, input_file=input_file, output_file=output_file,
                                   timeout=timeout, stream_hash=stream_hash)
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


@contextlib.contextmanager
def exclusive_file(path):
    # Parent FDs pin POSIX writes; O_EXCL prevents replacing an existing final file.
    with parent_handle(path) as (name, parent):
        flags = os.O_CREAT | os.O_EXCL | os.O_WRONLY | getattr(os, "O_BINARY", 0)
        fd = os.open(name if parent is not None else path, flags, 0o600, dir_fd=parent)
        with os.fdopen(fd, "wb") as stream:
            yield stream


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


def dump_db(compose, path, env=None, *, capture_digest=False):
    with exclusive_file(path) as output:
        result = exec_db(compose, ["sh", "-c", '''
export PGPASSWORD="$POSTGRES_PASSWORD"
exec pg_dump -h db -U "$POSTGRES_USER" -d "$POSTGRES_DB" \
  --format=custom --no-owner --no-privileges --lock-wait-timeout=10s
'''], env=env, output_file=output, **({'stream_hash': True} if capture_digest else {}))
        output.flush()
        os.fsync(output.fileno())
    if capture_digest:
        if not isinstance(result, dict) or set(result) != {"sha256", "bytes"}:
            raise RuntimeError("Missing streamed dump digest.")
        return result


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


def inspect_container(container_id, *, env=None):
    mounts = json.loads(command(["docker", "inspect", "--format", "{{json .Mounts}}", container_id], env=env))
    bind = next((m for m in mounts if m["Destination"] == "/var/lib/postgresql/data"), None)
    if not bind or bind["Type"] != "bind":
        raise RuntimeError("Expected PostgreSQL 17 host bind mount was not found.")
    state = command([
        "docker", "inspect", "--format",
        "{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{end}}", container_id,
    ], env=env).decode().strip()
    if state != "running healthy":
        raise RuntimeError("Database must already be running and healthy; source is not started automatically.")
    return {"container_id": container_id, "bind_source": bind["Source"], "state": state}


class ComposeTarget:
    """Explicit deployment selection; ambient interpolation cannot override its env file."""

    def __init__(self, files, project, env_file):
        if not files or not re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,62}", project):
            raise ValueError("Invalid explicit Compose target.")
        self.files = tuple(Path(f).resolve(strict=True) for f in files)
        self.env_file = Path(env_file).resolve(strict=True)
        if not all(p.is_file() for p in (*self.files, self.env_file)):
            raise ValueError("Compose inputs must be files.")
        self.project = project
        self.args = ["docker", "compose", "--project-directory", str(ROOT),
                     "--project-name", project, "--env-file", str(self.env_file)]
        for path in self.files:
            self.args += ["--file", str(path)]
        # Keep OS/Docker transport settings, not arbitrary Compose interpolation inputs.
        allowed = {"PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "HOME", "USERPROFILE",
                   "DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_CONFIG", "XDG_RUNTIME_DIR",
                   "SSL_CERT_FILE", "SSL_CERT_DIR"}
        self.env = {k: v for k, v in os.environ.items() if k.upper() in allowed}
        self.env["COMPOSE_DISABLE_ENV_FILE"] = "1"

    def model(self):
        command(self.args + ["config", "--quiet"], env=self.env)
        model = json.loads(command(self.args + ["config", "--format", "json"], env=self.env))
        if model.get("name") != self.project:
            raise RuntimeError("Compose project mismatch.")
        return model

    def validate_container(self, container_id, model):
        rows = json.loads(command(["docker", "inspect", container_id], env=self.env))
        if len(rows) != 1:
            raise RuntimeError("Expected exactly one source container.")
        config = rows[0]["Config"]
        labels = config.get("Labels") or {}
        if labels.get("com.docker.compose.project") != self.project or labels.get("com.docker.compose.service") != "db":
            raise RuntimeError("Source Compose labels mismatch.")
        expected = model["services"]["db"]
        actual_env = dict(x.split("=", 1) for x in config.get("Env", []) if "=" in x)
        PRIVATE_VALUES.extend(str(v) for v in actual_env.values() if v)
        for key in ("POSTGRES_DB", "POSTGRES_USER", "POSTGRES_PASSWORD"):
            if not expected["environment"].get(key) or actual_env.get(key) != str(expected["environment"][key]):
                raise RuntimeError("Source database environment mismatch.")
        bind = next((v for v in expected["volumes"] if v["target"] == "/var/lib/postgresql/data"), {})
        mounts = rows[0].get("Mounts", [])
        actual = next((v for v in mounts if v["Destination"] == "/var/lib/postgresql/data"), {})
        if bind.get("type") != "bind" or actual.get("Type") != "bind" or Path(actual.get("Source", "")).resolve() != Path(bind.get("source", "")).resolve():
            raise RuntimeError("Source database mount mismatch.")
        if config.get("Image") != expected.get("image"):
            raise RuntimeError("Source database image mismatch.")


def backup(output_dir, *, target=None, quiet=False, defer_validation=False):
    if target is None:
        if defer_validation:
            raise ValueError("Deferred validation requires an explicit deployment.")
        return _backup(output_dir, quiet=quiet)
    try:
        return _backup(output_dir, target=target, quiet=quiet, defer_validation=defer_validation)
    except (RuntimeError, OSError, ValueError, KeyError, subprocess.TimeoutExpired):
        # Explicit deployments may contain unrelated webhook/API secrets. Do not
        # expose raw Compose/SQL diagnostics even before PRIVATE_VALUES is known.
        checkpoint()
        raise RuntimeError("Explicit Compose backup failed; verify deployment selection.") from None


def _backup(output_dir, *, target=None, quiet=False, defer_validation=False):
    compose = target.args if target else ["docker", "compose", "--file", str(ROOT / "compose.yaml")]
    env = target.env if target else None
    if target:
        model = target.model()
    else:
        command(compose + ["config", "--quiet"])
        model = json.loads(command(compose + ["config", "--format", "json"]))
    config = model["services"]["db"]
    PRIVATE_VALUES.append(str(config["environment"].get("POSTGRES_PASSWORD", "")))
    if config["image"] != "postgres:17":
        raise RuntimeError("This runbook requires the existing postgres:17 service.")
    container_id = command(compose + ["ps", "--quiet", "db"], env=env).decode().strip()
    if not container_id:
        raise RuntimeError("Source db is not running; it will not be started or replaced automatically.")
    if len(container_id.splitlines()) != 1:
        raise RuntimeError("Expected exactly one source database.")
    if target:
        target.validate_container(container_id, model)
    source_state = inspect_container(container_id, env=env) if target else inspect_container(container_id)
    actual_database = exec_db(compose, ["printenv", "POSTGRES_DB"], env=env).decode().strip()
    mount = next(m for m in config["volumes"] if m["target"] == "/var/lib/postgresql/data")
    host_path = Path(mount["source"])
    version_check = "host file"
    try:
        version = (host_path / "PG_VERSION").read_text().strip()
    except PermissionError:
        # WSL users may not own PostgreSQL's 0700 folder. Preserve its permissions.
        version = exec_db(compose, ["cat", "/var/lib/postgresql/data/PG_VERSION"], env=env).decode().strip()
        version_check = "same bind-mounted file via container; host permission unchanged"
    if version != "17":
        raise RuntimeError("Host data folder does not identify PostgreSQL 17.")
    output_dir = storage_dir(output_dir)
    stamp = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    archive = output_dir / f"postgres_{stamp}_{uuid.uuid4().hex[:8]}.dump"
    captured = dump_db(compose, archive, env, capture_digest=defer_validation)
    with archive.open("rb") as stream:
        listing = exec_db(compose, ["pg_restore", "--list"], env=env, input_file=stream)
    metadata = {
        "format": "postgres-custom", "created_at_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "source_database": actual_database, "image": "postgres:17",
        "archive_sha256": None if defer_validation else sha256(archive), "archive_bytes": archive.stat().st_size,
        "archive_entries": sum(bool(line.strip()) and not line.startswith(b";") for line in listing.splitlines()),
        "source_state": source_state, "host_pg_version": "17", "version_check": version_check,
        **({"validation_deferred": True, "capture_sha256": captured["sha256"],
            "capture_bytes": captured["bytes"]} if defer_validation else fingerprints(compose, archive, env)),
    }
    if target:
        current = command(compose + ["ps", "--quiet", "db"], env=env).decode().strip()
        if current != container_id or target.model() != model:
            raise RuntimeError("Source deployment changed during backup.")
        target.validate_container(current, model)
        if inspect_container(current, env=env) != source_state:
            raise RuntimeError("Source state changed during backup.")
    write_json(Path(str(archive) + ".json"), metadata)
    if not quiet and not defer_validation:
        print(f"BACKUP_OK: {archive}", flush=True)
        print(f"ARCHIVE_OK: {metadata['archive_bytes']} bytes; SHA256={metadata['archive_sha256']}", flush=True)
    return archive, metadata


def finalize_backup(archive, metadata, *, target):
    """Validate a captured dump after API recovery; never restore or query application rows."""
    if metadata.get("validation_deferred") is not True:
        raise RuntimeError("Expected this run's deferred PostgreSQL capture.")
    sidecar = Path(str(archive) + ".json")
    if json.loads(sidecar.read_text(encoding="utf-8")) != metadata:
        raise RuntimeError("Captured PostgreSQL metadata changed.")
    captured_hash = metadata.get("capture_sha256")
    if (not isinstance(captured_hash, str) or not re.fullmatch(r"[0-9a-f]{64}", captured_hash)
            or metadata.get("capture_bytes") != archive.stat().st_size or sha256(archive) != captured_hash):
        raise RuntimeError("Captured database checksum mismatch.")
    current = command(target.args + ["ps", "--quiet", "db"], env=target.env).decode().strip()
    if current != metadata["source_state"]["container_id"]:
        raise RuntimeError("Source database identity changed.")
    target.validate_container(current, target.model())
    result = dict(metadata)
    result.pop("validation_deferred")
    result.pop("capture_sha256")
    result.pop("capture_bytes")
    result.update(archive_sha256=sha256(archive), archive_bytes=archive.stat().st_size,
                  **fingerprints(target.args, archive, target.env))
    pending = Path(str(archive) + ".validated.json")
    write_json(pending, result)
    os.replace(pending, sidecar)
    return result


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
    backup_parser.add_argument("--compose-file", type=Path, action="append")
    backup_parser.add_argument("--project-name")
    backup_parser.add_argument("--env-file", type=Path)
    backup_parser.add_argument("--verify", action="store_true")
    backup_parser.add_argument("--test-root", type=Path, default=ROOT / "infra/runtime/restore-tests")
    verify_parser = sub.add_parser("verify")
    verify_parser.add_argument("archive", type=Path)
    verify_parser.add_argument("--test-root", type=Path, default=ROOT / "infra/runtime/restore-tests")
    args = parser.parse_args()
    if args.action == "backup":
        selected = (args.compose_file, args.project_name, args.env_file)
        if any(selected) and not all(selected):
            parser.error("--compose-file, --project-name and --env-file must be supplied together")
        target = ComposeTarget(*selected) if all(selected) else None
        archive, metadata = backup(args.output_dir, target=target) if target else backup(args.output_dir)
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

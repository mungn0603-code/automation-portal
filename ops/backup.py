"""F19 local DB/PDF bundles. No production consistency adapter is enabled.

CLI create deliberately fails closed until a reviewed write-control adapter exists.
Synthetic callers may inject a controller; configuration cannot assert quiescence.
This module never restores, deletes backups, stops services or copies externally.
"""
import argparse
import contextlib
from collections import namedtuple
import datetime as dt
import hashlib
import importlib.util
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import signal
import threading
import contextvars
import stat
import sys
import time
import uuid

_spec = importlib.util.spec_from_file_location("f19_postgres", Path(__file__).with_name("postgres.py"))
pg = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(pg)
ROOT = Path(__file__).resolve().parents[1]
GIB = 1024 ** 3
HEX = re.compile(r"[0-9a-f]{64}")
SHA = re.compile(r"[0-9a-f]{40}")
ID = re.compile(r"[0-9]{8}T[0-9]{6}Z_[0-9a-f]{32}")
PDF = re.compile(r"(?:[0-9a-f]{32}|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})\.pdf")
STATUS = {"incomplete", "local_complete", "consistency_verified", "external_verified", "restore_verified"}
POLICY = {"schedule": "02:30", "timezone": "Asia/Seoul", "scheduler": "launchd",
          "external_storage": "google_drive_shared_drive_streaming",
          "external_database_days": 14, "external_pdf_days": 7,
          "pdf_mode": "daily_full", "external_encryption_required": True,
          "monthly_months": 6, "monthly_scope": "unconfirmed", "local_retention": "unconfirmed"}
CONFIG_KEYS = {"compose_files", "project_name", "env_file", "documents_dir", "backup_root",
               "source_commit", "database_estimate_bytes", "reserve_bytes"}


class BackupError(RuntimeError):
    """Stable, non-sensitive diagnostics; never wrap arbitrary subprocess text."""


def fail(code):
    raise BackupError(code)


def regular(path):
    value = path.lstat()
    if (not stat.S_ISREG(value.st_mode) or value.st_nlink != 1
            or getattr(value, "st_file_attributes", 0) & 0x400):
        fail("UNSAFE_FILE")
    return value


def checked(path, *, directory=False):
    path = Path(path)
    if not path.is_absolute() or ".." in path.parts:
        fail("ABSOLUTE_SAFE_PATH_REQUIRED")
    for part in (*reversed(path.parents), path):
        value = part.lstat()
        if stat.S_ISLNK(value.st_mode) or getattr(value, "st_file_attributes", 0) & 0x400:
            fail("LINK_PATH_REJECTED")
    if directory:
        if not stat.S_ISDIR(path.lstat().st_mode):
            fail("DIRECTORY_REQUIRED")
    else:
        regular(path)
    return path


def signature(value):
    # Windows Python 3.13 path.stat and handle.fstat disagree on legacy ctime
    # (creation vs change time). Use stable birthtime there; POSIX keeps ctime.
    change = getattr(value, "st_birthtime_ns", 0) if os.name == "nt" else value.st_ctime_ns
    return (value.st_dev, value.st_ino, value.st_size, value.st_mtime_ns, change)


@contextlib.contextmanager
def reader(path):
    checked(path)
    before = regular(path)
    with pg.open_regular(path) as stream:
        if signature(os.fstat(stream.fileno())) != signature(before):
            fail("FILE_CHANGED")
        yield stream
        if signature(os.fstat(stream.fileno())) != signature(before) or signature(regular(path)) != signature(before):
            fail("FILE_CHANGED")


def file_info(path):
    digest = hashlib.sha256()
    size = 0
    with reader(path) as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            pg.checkpoint()
            digest.update(block)
            size += len(block)
    return {"size": size, "sha256": digest.hexdigest()}


MAX_JSON_BYTES = 16 * 1024 * 1024


def json_snapshot(path):
    """Bounded raw bytes plus identity; reader checks the open handle and path."""
    with reader(path) as stream:
        before = os.fstat(stream.fileno())
        if before.st_size > MAX_JSON_BYTES:
            fail("JSON_TOO_LARGE")
        raw = bytearray()
        while True:
            pg.checkpoint()
            block = stream.read(min(1024 * 1024, MAX_JSON_BYTES + 1 - len(raw)))
            if not block:
                break
            raw.extend(block)
            if len(raw) > MAX_JSON_BYTES:
                fail("JSON_TOO_LARGE")
    return bytes(raw), signature(before)


def parse_json(raw):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                fail("DUPLICATE_JSON_KEY")
            result[key] = value
        return result
    return json.loads(raw, object_pairs_hook=unique)


def read_json(path):
    raw, _ = json_snapshot(path)
    return parse_json(raw)


def write_json(path, value):
    with pg.exclusive_file(path) as stream:
        stream.write((json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode("utf-8"))
        stream.flush()
        os.fsync(stream.fileno())


def integer(value, *, minimum=0):
    if type(value) is not int or value < minimum:
        fail("INVALID_INTEGER")
    return value


def disjoint(a, b):
    return a != b and a not in b.parents and b not in a.parents


def git_metadata_path(value, base):
    # Windows-created linked worktrees contain drive paths even when read in WSL.
    value = value.strip().replace("\\", "/")
    if os.name != "nt" and re.match(r"[A-Za-z]:/", value):
        value = "/mnt/" + value[0].lower() + value[2:]
    path = Path(value)
    return (path if path.is_absolute() else base / path).resolve()


def git_directories():
    # Read Git registration only; no fetch, optional index refresh or config writes.
    marker = ROOT / ".git"
    if marker.is_file():
        text = marker.read_text(encoding="utf-8").strip()
        if not text.startswith("gitdir: "):
            fail("WORKTREE_PROTECTION_UNAVAILABLE")
        gitdir = git_metadata_path(text[8:], ROOT)
    else:
        gitdir = marker
    common = gitdir
    if (gitdir / "commondir").is_file():
        common = git_metadata_path((gitdir / "commondir").read_text(encoding="utf-8"), gitdir)
    if not common.is_dir():
        fail("WORKTREE_PROTECTION_UNAVAILABLE")
    return gitdir, common


def worktree_roots():
    gitdir, common = git_directories()
    roots = {ROOT, common.parent.resolve()}
    registry = common / "worktrees"
    if registry.is_dir():
        for entry in registry.iterdir():
            file = entry / "gitdir"
            if not file.is_file():
                fail("WORKTREE_PROTECTION_UNAVAILABLE")
            roots.add(git_metadata_path(file.read_text(encoding="utf-8"), entry).parent)
    return roots


def load_config(path):
    path = checked(path)
    config_info = file_info(path)
    cfg = read_json(path)
    if not isinstance(cfg, dict) or set(cfg) != CONFIG_KEYS:
        fail("INVALID_CONFIG_KEYS")
    if not isinstance(cfg["source_commit"], str) or not SHA.fullmatch(cfg["source_commit"]):
        fail("INVALID_SOURCE_SHA")
    if not isinstance(cfg["compose_files"], list) or not cfg["compose_files"]:
        fail("COMPOSE_FILES_REQUIRED")
    cfg["compose_files"] = [checked(p) for p in cfg["compose_files"]]
    if len(set(cfg["compose_files"])) != len(cfg["compose_files"]):
        fail("DUPLICATE_COMPOSE_FILE")
    cfg["env_file"] = checked(cfg["env_file"])
    cfg["documents_dir"] = checked(cfg["documents_dir"], directory=True)
    cfg["backup_root"] = checked(cfg["backup_root"], directory=True)
    if any(not disjoint(cfg["backup_root"], p) for p in worktree_roots()):
        fail("BACKUP_ROOT_OVERLAPS_WORKTREE")
    for source in (cfg["documents_dir"], ROOT, path, cfg["env_file"], *cfg["compose_files"]):
        if not disjoint(cfg["backup_root"], source):
            fail("BACKUP_ROOT_OVERLAPS_SOURCE")
    integer(cfg["database_estimate_bytes"], minimum=1)
    integer(cfg["reserve_bytes"], minimum=1)
    cfg["target"] = pg.ComposeTarget(cfg["compose_files"], cfg["project_name"], cfg["env_file"])
    cfg["_inputs"] = [(p, file_info(p)) for p in (path, cfg["env_file"], *cfg["compose_files"])]
    if cfg["_inputs"][0][1] != config_info:
        fail("CONFIGURATION_CHANGED")
    return cfg


def database_path(value):
    # Match ComposeTarget mount comparison, while refusing symlink aliases.
    try:
        path = checked(value, directory=True)
        resolved = path.resolve(strict=True)
        if resolved != path:
            fail("DATABASE_PATH_UNVERIFIED")
        return resolved
    except (OSError, ValueError):
        fail("DATABASE_PATH_UNVERIFIED")


class RootGuard:
    """Identity checks supplement private POSIX ownership, not same-UID isolation."""
    def __init__(self, root):
        self.root = checked(root, directory=True)
        self.chain = [(p, pg.identity(p.lstat())) for p in (*reversed(root.parents), root)]
        self.lock = None
        self.check()

    def check(self):
        for path, expected in self.chain:
            value = path.lstat()
            if (pg.identity(value) != expected or not stat.S_ISDIR(value.st_mode)
                    or getattr(value, "st_file_attributes", 0) & 0x400):
                fail("BACKUP_PATH_CHANGED")
            if os.name != "nt":
                if value.st_uid not in (0, os.getuid()):
                    fail("UNTRUSTED_BACKUP_OWNER")
                writable = value.st_mode & 0o022
                sticky_parent = path != self.root and value.st_uid == 0 and value.st_mode & stat.S_ISVTX
                if writable and not sticky_parent:
                    fail("UNSAFE_BACKUP_PERMISSIONS")
                if path == self.root and value.st_uid != os.getuid():
                    fail("UNTRUSTED_BACKUP_OWNER")
        if self.lock is not None:
            self.lock.check()


CURRENT_CANCEL = contextvars.ContextVar("f19_cancellation", default=None)
RECOVERY_SECONDS = 60.0


class Cancellation:
    """Signal handlers only set a flag; checkpoints unwind through API recovery."""
    def __init__(self):
        self.requested = False
        self.recovering = False
        self.deadline = None
        self.guard = None
        self.previous = {}

    def request(self, signum, frame):
        self.requested = True

    def checkpoint(self):
        if self.recovering:
            if time.monotonic() >= self.deadline:
                fail("API_RECOVERY_TIMEOUT")
            return
        if self.guard is not None:
            self.guard.check()
        if self.requested:
            fail("BACKUP_CANCELLED")

    def __enter__(self):
        if threading.current_thread() is not threading.main_thread():
            fail("SIGNAL_CONTROL_REQUIRES_MAIN_THREAD")
        if hasattr(signal, "getitimer") and signal.getitimer(signal.ITIMER_REAL) != (0.0, 0.0):
            fail("EXISTING_RECOVERY_TIMER")
        try:
            for signum in (signal.SIGTERM, signal.SIGINT):
                self.previous[signum] = signal.signal(signum, self.request)
        except BaseException:
            for signum, handler in self.previous.items(): signal.signal(signum, handler)
            raise
        self.token = CURRENT_CANCEL.set(self)
        return self

    def __exit__(self, *exc):
        CURRENT_CANCEL.reset(self.token)
        for signum, handler in self.previous.items():
            signal.signal(signum, handler)

    @contextlib.contextmanager
    def recovery(self):
        self.recovering = True
        self.deadline = time.monotonic() + RECOVERY_SECONDS
        previous = None
        def expired(signum, frame):
            fail("API_RECOVERY_TIMEOUT")
        try:
            if hasattr(signal, "setitimer"):
                previous = signal.signal(signal.SIGALRM, expired)
                signal.setitimer(signal.ITIMER_REAL, RECOVERY_SECONDS)
            yield
        finally:
            if previous is not None:
                signal.setitimer(signal.ITIMER_REAL, 0)
                signal.signal(signal.SIGALRM, previous)
            self.recovering = False
            self.deadline = None


def recovery_call(method, *args):
    cancellation = CURRENT_CANCEL.get()
    cancellation.checkpoint()
    remaining = max(0.001, cancellation.deadline - time.monotonic())
    result = method(*args, timeout=remaining)
    cancellation.checkpoint()
    return result


@contextlib.contextmanager
def recovery_scope():
    cancellation = CURRENT_CANCEL.get()
    if cancellation is None:
        fail("CANCELLATION_CONTROL_REQUIRED")
    with cancellation.recovery():
        yield


def durable_stop_intent(journal):
    # Root already exists. Synchronize every ancestor through the filesystem root
    # before allowing the service side effect; unsupported platforms are documented.
    journal.update(phase="stop_requested", stop_intent=True)
    sync_dir(journal.stage)
    for path in (journal.stage.parent, *journal.stage.parent.parents):
        sync_dir(path)
    journal.guard.check()
    pg.checkpoint()


class BundleLock:
    """Advisory host-local lock. Windows byte locking is for synthetic compatibility."""

    def __init__(self, root):
        self.path = root / ".f19.lock"
        self.stream = None

    def __enter__(self):
        if self.path.exists() or self.path.is_symlink():
            regular(self.path)
        fd = None
        try:
            with pg.parent_handle(self.path) as (name, parent):
                fd = os.open(name if parent is not None else self.path, os.O_CREAT | os.O_RDWR | getattr(os, "O_NOFOLLOW", 0), 0o600, dir_fd=parent)
            self.stream = os.fdopen(fd, "r+b", buffering=0)
        except BaseException:
            if fd is not None:
                os.close(fd)
            raise
        try:
            self.check()
            if os.name == "nt":
                import msvcrt
                if os.fstat(fd).st_size == 0:
                    self.stream.write(b"0")
                self.stream.seek(0)
                msvcrt.locking(fd, msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BaseException as error:
            self.stream.close()
            self.stream = None
            if isinstance(error, OSError):
                fail("BACKUP_ALREADY_RUNNING")
            raise
        self.check()
        return self

    def check(self):
        value = regular(self.path)
        actual = os.fstat(self.stream.fileno())
        if pg.identity(value) != pg.identity(actual) or actual.st_nlink != 1:
            fail("LOCK_REPLACED")

    def __exit__(self, *exc):
        if self.stream:
            if os.name == "nt":
                import msvcrt
                self.stream.seek(0)
                msvcrt.locking(self.stream.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                import fcntl
                fcntl.flock(self.stream.fileno(), fcntl.LOCK_UN)
            self.stream.close()
        # Never unlink: another process may already hold/open the same inode.


def inventory(root, *, hashing=True):
    checked(root, directory=True)
    result = {}
    for p in sorted(root.iterdir()):
        if not PDF.fullmatch(p.name):
            fail("UNSUPPORTED_DOCUMENT_ENTRY")
        value = regular(p)
        result[p.name] = {**(file_info(p) if hashing else {"size": value.st_size}), "signature": signature(value)}
    return result


def space(root, needed):
    if shutil.disk_usage(root).free < needed:
        fail("INSUFFICIENT_DISK")


def copy_document(source, destination, expected):
    digest = hashlib.sha256()
    size = 0
    with reader(source) as incoming, pg.exclusive_file(destination) as outgoing:
        if signature(os.fstat(incoming.fileno())) != expected["signature"]:
            fail("DOCUMENT_CHANGED")
        for block in iter(lambda: incoming.read(1024 * 1024), b""):
            pg.checkpoint()
            outgoing.write(block)
            digest.update(block)
            size += len(block)
        outgoing.flush()
        os.fsync(outgoing.fileno())
    if size != expected["size"] or ("sha256" in expected and digest.hexdigest() != expected["sha256"]):
        fail("DOCUMENT_CHANGED")
    return {"size": size, "sha256": digest.hexdigest()}


def validate_model(cfg):
    model = cfg["target"].model()
    mounts = model.get("services", {}).get("api", {}).get("volumes", [])
    bind = [v for v in mounts if v.get("target") == "/data/documents"]
    if len(bind) != 1 or bind[0].get("type") != "bind":
        fail("API_DOCUMENT_BIND_REQUIRED")
    if checked(bind[0]["source"], directory=True) != cfg["documents_dir"]:
        fail("DOCUMENT_SOURCE_MISMATCH")
    db_mounts = model.get("services", {}).get("db", {}).get("volumes", [])
    db = [v for v in db_mounts if v.get("target") == "/var/lib/postgresql/data"]
    if len(db) != 1 or db[0].get("type") != "bind":
        fail("DATABASE_BIND_REQUIRED")
    # No database files are read here.
    if not disjoint(cfg["backup_root"], database_path(db[0]["source"])):
        fail("BACKUP_ROOT_OVERLAPS_DATABASE")


def tool_version():
    gitdir, common = git_directories()
    head = (gitdir / "HEAD").read_text(encoding="utf-8").strip()
    if head.startswith("ref: "):
        ref = head[5:]
        if not re.fullmatch(r"refs/heads/[A-Za-z0-9_./-]+", ref) or any(p in ("", ".", "..") for p in ref.split("/")):
            fail("TOOL_COMMIT_UNKNOWN")
        loose = common / ref
        if loose.is_file():
            commit = loose.read_text(encoding="ascii").strip()
        else:
            commit = ""
            packed = common / "packed-refs"
            if packed.is_file():
                with packed.open(encoding="ascii") as stream:
                    for line in stream:
                        fields = line.split()
                        if len(fields) == 2 and fields[1] == ref:
                            commit = fields[0]
                            break
    else:
        commit = head
    if not SHA.fullmatch(commit):
        fail("TOOL_COMMIT_UNKNOWN")
    return {"commit": commit, "files": {p: file_info(ROOT / p)["sha256"]
            for p in ("ops/backup.py", "ops/postgres.py")}}


def states(*, complete=False, consistent=False):
    return {"incomplete": not complete, "local_complete": complete,
            "consistency_verified": consistent, "external_verified": False, "restore_verified": False}


def metadata_public(metadata):
    # Reuse PostgreSQL metadata, excluding host paths/container details and env values.
    keys = ("format", "created_at_utc", "image", "archive_sha256", "archive_bytes",
            "archive_entries", "host_pg_version", "schema_sha256", "data_sha256")
    return {k: metadata[k] for k in keys}


def check_inputs(cfg):
    if any(file_info(path) != expected for path, expected in cfg["_inputs"]):
        fail("CONFIGURATION_CHANGED")


EXECUTION_FLAGS = ("db_dump_success", "pdf_copy_success", "api_shutdown_verified", "consistency_verified",
                   "api_restart_success", "api_healthcheck_success", "local_integrity_verified",
                   "external_verified", "restore_verified")


def execution_state(backup_id):
    return {"backup_id": backup_id, "phase": "prepared", "api_initial_state": "unknown",
            "api_id": None, "stop_intent": False, "stop_owned": False,
            "api_exit_code": None, "api_oom_killed": None, "api_forced": None, "api_stop_reason": "unobserved",
            "shutdown_evidence_id": None, "http_drained": None, "background_drained": None,
            "other_writers_fenced": None, "shutdown_policy_verified": None,
            "backup_error": None, "recovery_error": None,
            "api_downtime_seconds": None, "total_seconds": None,
            **dict.fromkeys(EXECUTION_FLAGS, False)}


def error_code(error):
    code = str(error) if isinstance(error, BackupError) else "BACKUP_FAILED"
    return code if re.fullmatch(r"[A-Z_]{3,80}", code) else "BACKUP_FAILED"


def replace_owned_json(stage, name, value):
    if not re.fullmatch(r"[a-z-]+\.json", name):
        fail("UNSAFE_JOURNAL_NAME")
    temporary = stage / ("." + name + "." + uuid.uuid4().hex + ".next")
    owned = None
    try:
        with pg.exclusive_file(temporary) as stream:
            owned = pg.identity(os.fstat(stream.fileno()))
            stream.write((json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode("utf-8"))
            stream.flush()
            os.fsync(stream.fileno())
        with pg.parent_handle(temporary) as (temporary_name, parent):
            if pg.identity(regular(temporary)) != owned:
                fail("JOURNAL_TEMP_CHANGED")
            if parent is not None:
                os.replace(temporary_name, name, src_dir_fd=parent, dst_dir_fd=parent)
            else:
                os.replace(temporary, stage / name)
        sync_dir(stage)
    except BaseException:
        # Only this update's inode may be removed. Never mask the initial error.
        try:
            with pg.parent_handle(temporary) as (temporary_name, parent):
                if owned is not None and pg.identity(regular(temporary)) == owned:
                    os.unlink(temporary_name if parent is not None else temporary, dir_fd=parent)
        except (OSError, ValueError, BackupError):
            pass
        raise


class RunJournal:
    """Durable, allowlisted local progress, including stop intent before side effects."""
    def __init__(self, stage, backup_id, guard):
        self.stage = stage
        self.guard = guard
        self.data = execution_state(backup_id)
        self.persistence_failed = False
        self.update()

    def update(self, **values):
        self.guard.check()
        if not set(values) <= set(self.data):
            fail("UNSAFE_JOURNAL_FIELD")
        updated = {**self.data, **values}
        validate_execution(updated)
        self.data = updated
        replace_owned_json(self.stage, "run-state.json", updated)

    def safe_update(self, **values):
        # Disk/journal failure must not bypass the API recovery attempt.
        try:
            self.update(**values)
        except BaseException:
            self.persistence_failed = True


def validate_execution(value):
    if not isinstance(value, dict) or set(value) != set(execution_state("")):
        fail("INVALID_EXECUTION_STATE")
    if not isinstance(value["backup_id"], str) or not ID.fullmatch(value["backup_id"]):
        fail("INVALID_EXECUTION_STATE")
    for key in (*EXECUTION_FLAGS, "stop_intent", "stop_owned"):
        if type(value[key]) is not bool:
            fail("INVALID_EXECUTION_STATE")
    if value["api_initial_state"] not in ("unknown", "running", "stopped"):
        fail("INVALID_EXECUTION_STATE")
    if value["api_id"] is not None and (not isinstance(value["api_id"], str) or not HEX.fullmatch(value["api_id"])):
        fail("INVALID_EXECUTION_STATE")
    for key in ("api_oom_killed", "api_forced", "http_drained", "background_drained", "other_writers_fenced", "shutdown_policy_verified"):
        if value[key] is not None and type(value[key]) is not bool:
            fail("INVALID_EXECUTION_STATE")
    if value["api_exit_code"] is not None and (type(value["api_exit_code"]) is not int or not 0 <= value["api_exit_code"] <= 255):
        fail("INVALID_EXECUTION_STATE")
    if value["api_stop_reason"] not in ("unobserved", "requested_sigterm", "timeout", "unknown", "other"):
        fail("INVALID_EXECUTION_STATE")
    if value["shutdown_evidence_id"] is not None and (not isinstance(value["shutdown_evidence_id"], str) or not HEX.fullmatch(value["shutdown_evidence_id"])):
        fail("INVALID_EXECUTION_STATE")
    if value["phase"] not in ("prepared", "stop_requested", "capturing", "recovering_api", "postprocessing", "complete", "failed"):
        fail("INVALID_EXECUTION_STATE")
    for key in ("backup_error", "recovery_error"):
        if value[key] is not None and (not isinstance(value[key], str) or not re.fullmatch(r"[A-Z_]{3,80}", value[key])):
            fail("INVALID_EXECUTION_STATE")
    for key in ("api_downtime_seconds", "total_seconds"):
        if value[key] is not None and (type(value[key]) not in (int, float) or not 0 <= value[key] < 10 ** 8):
            fail("INVALID_EXECUTION_STATE")


class ServiceControl:
    """Disabled protocol. No Docker implementation or arbitrary command/service input.

    A later approved adapter must observe identities, runtime termination evidence,
    background drain, writer coverage and this run's stop receipt independently.
    """
    def initial_api(self, cfg): fail("SERVICE_CONTROL_DISABLED")
    def postgres_running(self, cfg): fail("SERVICE_CONTROL_DISABLED")
    def request_api_stop(self, cfg, api_id, run_id): fail("SERVICE_CONTROL_DISABLED")
    def stop_receipt(self, cfg, api_id, run_id, *, timeout): fail("SERVICE_CONTROL_DISABLED")
    def shutdown_result(self, cfg, receipt): fail("SERVICE_CONTROL_DISABLED")
    def api_still_stopped(self, cfg, receipt): fail("SERVICE_CONTROL_DISABLED")
    def restart_api(self, cfg, receipt, *, timeout): fail("SERVICE_CONTROL_DISABLED")
    def api_healthy(self, cfg, receipt, *, timeout): fail("SERVICE_CONTROL_DISABLED")


class APIStopController:
    """Stop/capture/recover choreography, only usable with an injected service adapter."""
    method = "api-graceful-stop"

    def __init__(self, services, *, clock=time.monotonic):
        self.services = services
        self.clock = clock
        self.active = False
        self.cfg = None
        self.receipt = None

    def receipt_owned(self, receipt, api_id, run_id):
        if not isinstance(receipt, dict) or set(receipt) != {"api_id", "run_id", "owned", "unchanged"}:
            fail("STOP_OWNERSHIP_UNKNOWN")
        if receipt["api_id"] != api_id or receipt["run_id"] != run_id:
            fail("STOP_OWNERSHIP_UNKNOWN")
        if type(receipt["owned"]) is not bool or type(receipt["unchanged"]) is not bool or receipt["owned"] == receipt["unchanged"]:
            fail("STOP_OWNERSHIP_UNKNOWN")
        return receipt["owned"]

    def validate_shutdown(self, result):
        keys = {"state", "exit_code", "oom_killed", "forced", "reason", "policy_verified",
                "http_drained", "background_drained", "other_writers_fenced", "evidence_id"}
        if not isinstance(result, dict) or set(result) != keys:
            fail("SHUTDOWN_UNVERIFIED")
        if (result["state"] != "exited" or type(result["exit_code"]) is not int
                or result["exit_code"] not in (0, 143) or result["oom_killed"] is not False
                or result["forced"] is not False or result["reason"] != "requested_sigterm"
                or any(result[k] is not True for k in ("policy_verified", "http_drained", "background_drained", "other_writers_fenced"))
                or not isinstance(result["evidence_id"], str) or not HEX.fullmatch(result["evidence_id"])):
            fail("SHUTDOWN_UNVERIFIED")

    def check(self):
        pg.checkpoint()
        if (not self.active or self.services.postgres_running(self.cfg) is not True
                or self.services.api_still_stopped(self.cfg, self.receipt) is not True):
            fail("CONSISTENCY_LOST")

    @contextlib.contextmanager
    def window(self, cfg, *, journal):
        if CURRENT_CANCEL.get() is None:
            fail("CANCELLATION_CONTROL_REQUIRED")
        self.cfg = cfg
        initial = self.services.initial_api(cfg)
        if (not isinstance(initial, dict) or set(initial) != {"api_id", "running", "healthy"}
                or not isinstance(initial["api_id"], str) or not HEX.fullmatch(initial["api_id"])
                or type(initial["running"]) is not bool or type(initial["healthy"]) is not bool):
            fail("API_INITIAL_STATE_UNKNOWN")
        journal.update(api_id=initial["api_id"], api_initial_state="running" if initial["running"] else "stopped")
        if not initial["running"]:
            fail("API_INITIALLY_STOPPED")
        if not initial["healthy"] or self.services.postgres_running(cfg) is not True:
            fail("INITIAL_SERVICE_UNHEALTHY")
        run_id = journal.data["backup_id"]
        stop_intent = False
        primary = None
        started = None
        self.receipt = None
        try:
            durable_stop_intent(journal)
            stop_intent = True
            started = self.clock()
            self.receipt = self.services.request_api_stop(cfg, initial["api_id"], run_id)
            pg.checkpoint()
            if not self.receipt_owned(self.receipt, initial["api_id"], run_id):
                fail("API_STOP_NOT_ACCEPTED")
            journal.update(stop_owned=True)
            result = self.services.shutdown_result(cfg, self.receipt)
            if isinstance(result, dict):
                observed = {}
                for source, target in (("oom_killed", "api_oom_killed"), ("forced", "api_forced"),
                                       ("http_drained", "http_drained"), ("background_drained", "background_drained"),
                                       ("other_writers_fenced", "other_writers_fenced"), ("policy_verified", "shutdown_policy_verified")):
                    observed[target] = result.get(source) if type(result.get(source)) is bool else None
                code = result.get("exit_code")
                observed["api_exit_code"] = code if type(code) is int and 0 <= code <= 255 else None
                reason = result.get("reason")
                observed["api_stop_reason"] = reason if reason in ("requested_sigterm", "timeout", "unknown") else "other"
                evidence = result.get("evidence_id")
                observed["shutdown_evidence_id"] = evidence if isinstance(evidence, str) and HEX.fullmatch(evidence) else None
                journal.update(**observed)
            self.validate_shutdown(result)
            journal.update(api_shutdown_verified=True, phase="capturing")
            self.active = True
            self.check()
            yield self
            self.check()
        except BaseException as error:
            primary = error
            journal.safe_update(backup_error=error_code(error))
            raise
        finally:
            self.active = False
            recovery_error = None
            recovery_phase = "STOP_OWNERSHIP_UNKNOWN"
            if stop_intent:
                try:
                    with recovery_scope():
                        try:
                            owned = self.receipt_owned(self.receipt, initial["api_id"], run_id)
                        except BackupError:
                            self.receipt = recovery_call(self.services.stop_receipt, cfg, initial["api_id"], run_id)
                            owned = self.receipt_owned(self.receipt, initial["api_id"], run_id)
                        if owned:
                            journal.safe_update(stop_owned=True, phase="recovering_api")
                            recovery_phase = "API_RESTART_FAILED"
                            if recovery_call(self.services.restart_api, cfg, self.receipt) is not True:
                                fail("API_RESTART_FAILED")
                            journal.safe_update(api_restart_success=True)
                            recovery_phase = "API_HEALTHCHECK_FAILED"
                            if recovery_call(self.services.api_healthy, cfg, self.receipt) is not True:
                                fail("API_HEALTHCHECK_FAILED")
                            journal.safe_update(api_healthcheck_success=True)
                except BaseException as error:
                    recovery_error = error_code(error) if isinstance(error, BackupError) else recovery_phase
                finally:
                    if started is not None:
                        journal.safe_update(api_downtime_seconds=max(0.0, self.clock() - started))
            if recovery_error:
                journal.safe_update(recovery_error=recovery_error, phase="failed")
                fail("BACKUP_AND_RECOVERY_FAILED" if primary else recovery_error)
            if journal.persistence_failed:
                fail("JOURNAL_WRITE_FAILED")


def allocate_stage(cfg):
    stamp = dt.datetime.now(dt.timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    backup_id = stamp + "_" + uuid.uuid4().hex
    stage = cfg["backup_root"] / ("." + backup_id + ".incomplete")
    stage.mkdir(mode=0o700)
    write_json(stage / ".owner.json", {"format": "f19-owner-v1", "backup_id": backup_id})
    write_json(stage / "status.json", states())
    write_json(stage / "publication-pending.json", {"format": "f19-publication-pending-v1", "backup_id": backup_id})
    return stage, backup_id


def capture_bundle(cfg, lease, stage, journal):
    """Only dump, stable copy and basic checks while the API is stopped."""
    lease.check()
    before = inventory(cfg["documents_dir"], hashing=False)
    space(cfg["backup_root"], cfg["database_estimate_bytes"] + sum(v["size"] for v in before.values()) + cfg["reserve_bytes"])
    archive, metadata = pg.backup(stage, target=cfg["target"], quiet=True, defer_validation=True)
    if archive.parent != stage or not re.fullmatch(r"postgres_[0-9TZ]+_[0-9a-f]{8}\.dump", archive.name):
        fail("DATABASE_OUTPUT_INVALID")
    if regular(archive).st_size != metadata["archive_bytes"]:
        fail("DATABASE_CAPTURE_SIZE_MISMATCH")
    journal.update(db_dump_success=True)
    lease.check()
    docs = stage / "documents"
    docs.mkdir(mode=0o700)
    copied = {}
    for name, expected in before.items():
        lease.check()
        space(cfg["backup_root"], expected["size"] + cfg["reserve_bytes"])
        copied[name] = copy_document(cfg["documents_dir"] / name, docs / name, expected)
    if inventory(cfg["documents_dir"], hashing=False) != before:
        fail("DOCUMENTS_CHANGED")
    lease.check()
    journal.update(pdf_copy_success=True, consistency_verified=True)
    capture_hash = metadata.get("capture_sha256", metadata.get("archive_sha256"))
    if not isinstance(capture_hash, str) or not HEX.fullmatch(capture_hash):
        fail("DATABASE_CAPTURE_HASH_MISSING")
    return archive, metadata, before, copied, capture_hash


def finalize_bundle(cfg, capture, stage, backup_id, journal):
    """Original PDFs are not read after API recovery; hash the captured copies only."""
    required = ("db_dump_success", "pdf_copy_success", "api_shutdown_verified", "consistency_verified",
                "api_restart_success", "api_healthcheck_success")
    if any(journal.data[k] is not True for k in required):
        fail("API_RECOVERY_OR_CONSISTENCY_UNVERIFIED")
    journal.update(phase="postprocessing")
    archive, captured_metadata, before, copied, capture_hash = capture
    if file_info(archive) != {"size": captured_metadata["archive_bytes"], "sha256": capture_hash}:
        fail("DATABASE_CHECKSUM_MISMATCH")
    for name in before:
        if file_info(stage / "documents" / name) != copied[name]:
            fail("CAPTURED_DOCUMENT_CHECKSUM_MISMATCH")
    metadata = pg.finalize_backup(archive, captured_metadata, target=cfg["target"])
    if file_info(archive) != {"size": metadata["archive_bytes"], "sha256": metadata["archive_sha256"]}:
        fail("DATABASE_CHECKSUM_MISMATCH")
    archive.rename(stage / "database.dump")
    regular(Path(str(archive) + ".json"))
    Path(str(archive) + ".json").unlink()
    write_json(stage / "database-metadata.json", metadata_public(metadata))
    check_inputs(cfg)
    manifest = {
        "format": "f19-bundle-v1", "backup_id": backup_id,
        "created_at_utc": dt.datetime.now(dt.timezone.utc).isoformat(),
        "source": {"commit": cfg["source_commit"], "deployment_version_verified": False},
        "tool": tool_version(),
        "database": {"path": "database.dump", **file_info(stage / "database.dump")},
        "database_metadata": {"path": "database-metadata.json", **file_info(stage / "database-metadata.json")},
        "documents": [{"path": "documents/" + name, **file_info(stage / "documents" / name)} for name in before],
        "consistency": {"method": "api-graceful-stop", "verified": True},
        "excluded": ["seed_classpath_pdfs_require_application_image", "nlp_data_and_models",
                     "secrets_and_tls", "postgres_global_roles_and_grants"],
        "status": states(complete=False, consistent=True),
        "execution": dict(journal.data), "policy": dict(POLICY), "license_review_complete": False,
    }
    write_json(stage / "manifest.json", manifest)
    verify(stage, allow_stage=True, provisional=True)
    journal.update(local_integrity_verified=True, phase="complete")
    manifest.update(status=states(complete=True, consistent=True), execution=dict(journal.data))
    replace_owned_json(stage, "manifest.json", manifest)
    verify(stage, allow_stage=True)
    sync_dir(stage / "documents")
    sync_dir(stage)
    return manifest


def create(config, *, controller=None, clock=time.monotonic):
    if controller is None:
        load_config(config)
        fail("CONSISTENCY_ADAPTER_UNAVAILABLE")
    with Cancellation() as cancellation, pg.execution(cancellation.checkpoint):
        return _create(config, controller=controller, clock=clock, cancellation=cancellation)


def _create(config, *, controller, clock, cancellation):
    started = clock()
    cfg = load_config(config)
    if controller is None:
        fail("CONSISTENCY_ADAPTER_UNAVAILABLE")
    validate_model(cfg)
    root = cfg["backup_root"]
    guard = RootGuard(root)
    cancellation.guard = guard
    with BundleLock(root) as lock:
        guard.lock = lock
        pg.checkpoint()
        before = inventory(cfg["documents_dir"], hashing=False)
        space(root, cfg["database_estimate_bytes"] + sum(v["size"] for v in before.values()) + cfg["reserve_bytes"])
        stage, backup_id = allocate_stage(cfg)
        journal = RunJournal(stage, backup_id, guard)
        try:
            with controller.window(cfg, journal=journal) as lease:
                capture = capture_bundle(cfg, lease, stage, journal)
            pg.checkpoint()
            journal.update(total_seconds=max(0.0, clock() - started))
            manifest = finalize_bundle(cfg, capture, stage, backup_id, journal)
            journal.update(total_seconds=max(0.0, clock() - started))
            manifest["execution"] = dict(journal.data)
            replace_owned_json(stage, "manifest.json", manifest)
            replace_owned_json(stage, "status.json", manifest["status"])
            final = root / backup_id
            if final.exists():
                fail("BACKUP_ID_COLLISION")
            pg.checkpoint()
            with pg.parent_handle(stage) as (name, parent):
                if parent is not None:
                    os.rename(name, final.name, src_dir_fd=parent, dst_dir_fd=parent)
                else:
                    stage.rename(final)
            stage = final
            journal.stage = final
            sync_dir(root)
            receipt = {"format": "f19-publication-v1", "backup_id": backup_id,
                       "manifest_sha256": file_info(final / "manifest.json")["sha256"]}
            write_json(final / "publication.json", receipt)
            sync_dir(final)
            sync_dir(root)
            pg.checkpoint()
            # Commit point: durable data + receipt precede removing the pending
            # marker. No fallible durability operation follows its removal. A
            # crash may resurrect pending, conservatively requiring operator review.
            with pg.parent_handle(final / "publication-pending.json") as (name, parent):
                if parent is not None:
                    os.unlink(name, dir_fd=parent)
                else:
                    (final / name).unlink()
            return final
        except BaseException as error:
            journal.safe_update(phase="failed", backup_error=journal.data["backup_error"] or (None if journal.data["recovery_error"] else error_code(error)),
                           total_seconds=max(0.0, clock() - started))
            try:
                guard.check()
                write_json(stage / "failure.json", {"status": states(), "reason": journal.data["backup_error"] or journal.data["recovery_error"] or "BACKUP_FAILED",
                                                    "recovery_error": journal.data["recovery_error"]})
            except BaseException:
                pass
            raise


def sync_dir(path):
    if os.name != "nt":
        fd = os.open(path, os.O_RDONLY | getattr(os, "O_DIRECTORY", 0))
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def safe_relative(value):
    if not isinstance(value, str) or not value or "\\" in value or ":" in value:
        fail("UNSAFE_MANIFEST_PATH")
    p = PurePosixPath(value)
    if p.is_absolute() or any(x in ("", ".", "..") for x in value.split("/")):
        fail("UNSAFE_MANIFEST_PATH")
    return p


def record(value, expected_path=None):
    if not isinstance(value, dict) or set(value) != {"path", "size", "sha256"}:
        fail("INVALID_FILE_RECORD")
    p = safe_relative(value["path"])
    integer(value["size"])
    if not isinstance(value["sha256"], str) or not HEX.fullmatch(value["sha256"]):
        fail("INVALID_FILE_HASH")
    if expected_path is not None and str(p) != expected_path:
        fail("UNEXPECTED_MANIFEST_PATH")
    return str(p)


def tree_files(root):
    files = set()
    def walk(directory):
        checked(directory, directory=True)
        for p in directory.iterdir():
            value = p.lstat()
            if stat.S_ISDIR(value.st_mode) and not (getattr(value, "st_file_attributes", 0) & 0x400):
                if p.relative_to(root).as_posix() != "documents":
                    fail("UNEXPECTED_DIRECTORY")
                walk(p)
            else:
                regular(p)
                files.add(p.relative_to(root).as_posix())
    walk(root)
    return files


# Only immutable primitives cross the verification boundary. No parsed mutable
# manifest is shared, and raw bytes are never included in public summaries.
_VerifiedManifest = namedtuple("_VerifiedManifest", "raw_bytes sha256 backup_id")


def _verified_manifest(bundle, *, allow_stage=False, provisional=False):
    bundle = checked(bundle, directory=True)
    if not allow_stage and not ID.fullmatch(bundle.name):
        fail("INCOMPLETE_OR_RENAMED_BUNDLE")
    if not allow_stage and ((bundle / "publication-pending.json").exists() or (bundle / "publication-pending.json").is_symlink()):
        fail("PUBLICATION_UNCONFIRMED")
    manifest_path = bundle / "manifest.json"
    manifest_bytes, manifest_identity = json_snapshot(manifest_path)
    manifest = parse_json(manifest_bytes)
    manifest_sha256 = hashlib.sha256(manifest_bytes).hexdigest()
    expected_keys = {"format", "backup_id", "created_at_utc", "source", "tool", "database", "database_metadata",
                     "documents", "consistency", "excluded", "status", "license_review_complete", "policy", "execution"}
    if not isinstance(manifest, dict) or set(manifest) != expected_keys or manifest["format"] != "f19-bundle-v1":
        fail("INVALID_MANIFEST")
    if manifest["policy"] != POLICY:
        fail("INVALID_POLICY")
    identity = manifest["backup_id"]
    if not isinstance(identity, str) or not ID.fullmatch(identity):
        fail("INVALID_BACKUP_ID")
    if bundle.name != identity and not (allow_stage and bundle.name == "." + identity + ".incomplete"):
        fail("INCOMPLETE_OR_RENAMED_BUNDLE")
    if (manifest["status"] != states(complete=not provisional, consistent=True)
            or not isinstance(manifest["status"], dict)
            or any(type(v) is not bool for v in manifest["status"].values())
            or manifest["license_review_complete"] is not False):
        fail("UNSUPPORTED_COMPLETION_STATE")
    if (not isinstance(manifest["consistency"], dict) or set(manifest["consistency"]) != {"method", "verified"}
            or manifest["consistency"]["verified"] is not True
            or not isinstance(manifest["consistency"]["method"], str)
            or not re.fullmatch(r"[a-z][a-z0-9_-]{0,63}", manifest["consistency"]["method"])):
        fail("CONSISTENCY_UNVERIFIED")
    if not isinstance(manifest["source"], dict) or manifest["source"].keys() != {"commit", "deployment_version_verified"} or manifest["source"]["deployment_version_verified"] is not False or not isinstance(manifest["source"]["commit"], str) or not SHA.fullmatch(manifest["source"]["commit"]):
        fail("INVALID_SOURCE_VERSION")
    tool = manifest["tool"]
    if not isinstance(tool, dict) or set(tool) != {"commit", "files"} or not isinstance(tool["commit"], str) or not SHA.fullmatch(tool["commit"]) or not isinstance(tool["files"], dict) or set(tool["files"]) != {"ops/backup.py", "ops/postgres.py"}:
        fail("INVALID_TOOL_VERSION")
    if not all(isinstance(v, str) and HEX.fullmatch(v) for v in tool["files"].values()):
        fail("INVALID_TOOL_HASH")
    execution = manifest["execution"]
    validate_execution(execution)
    if execution["backup_id"] != identity or execution != read_json(bundle / "run-state.json"):
        fail("EXECUTION_STATE_MISMATCH")
    required = ("db_dump_success", "pdf_copy_success", "api_shutdown_verified", "consistency_verified",
                "api_restart_success", "api_healthcheck_success")
    if (execution["api_initial_state"] != "running" or execution["api_id"] is None
            or execution["stop_intent"] is not True or execution["stop_owned"] is not True
            or execution["phase"] != ("postprocessing" if provisional else "complete")
            or execution["api_downtime_seconds"] is None or execution["total_seconds"] is None
            or any(execution[k] is not True for k in required)
            or execution["local_integrity_verified"] is not (not provisional)
            or execution["external_verified"] is not False or execution["restore_verified"] is not False
            or execution["backup_error"] is not None or execution["recovery_error"] is not None):
        fail("EXECUTION_UNVERIFIED")
    if (execution["api_exit_code"] not in (0, 143) or execution["api_oom_killed"] is not False
            or execution["api_forced"] is not False or execution["api_stop_reason"] != "requested_sigterm"
            or any(execution[k] is not True for k in ("http_drained", "background_drained", "other_writers_fenced", "shutdown_policy_verified"))
            or execution["shutdown_evidence_id"] is None):
        fail("SHUTDOWN_EVIDENCE_MISSING")
    if read_json(bundle / ".owner.json") != {"format": "f19-owner-v1", "backup_id": identity}:
        fail("OWNER_MISMATCH")
    if read_json(bundle / "status.json") != (states() if allow_stage else manifest["status"]):
        fail("STATUS_MISMATCH")
    try:
        parsed = dt.datetime.fromisoformat(manifest["created_at_utc"])
        if parsed.utcoffset() != dt.timedelta(0):
            fail("INVALID_TIMESTAMP")
    except (TypeError, ValueError):
        fail("INVALID_TIMESTAMP")
    if not isinstance(manifest["excluded"], list) or manifest["excluded"] != ["seed_classpath_pdfs_require_application_image", "nlp_data_and_models", "secrets_and_tls", "postgres_global_roles_and_grants"]:
        fail("INVALID_EXCLUSIONS")
    expected = {".owner.json", "status.json", "manifest.json", "run-state.json"}
    if allow_stage:
        if read_json(bundle / "publication-pending.json") != {"format": "f19-publication-pending-v1", "backup_id": identity}:
            fail("PUBLICATION_UNCONFIRMED")
        expected.add("publication-pending.json")
    else:
        receipt = read_json(bundle / "publication.json")
        expected.add("publication.json")
    records = [manifest["database"], manifest["database_metadata"]]
    record(records[0], "database.dump")
    record(records[1], "database-metadata.json")
    if not isinstance(manifest["documents"], list):
        fail("INVALID_DOCUMENT_LIST")
    for entry in manifest["documents"]:
        name = record(entry)
        parts = PurePosixPath(name).parts
        if len(parts) != 2 or parts[0] != "documents" or not PDF.fullmatch(parts[1]):
            fail("INVALID_DOCUMENT_PATH")
        records.append(entry)
    for entry in records:
        name = entry["path"]
        if name in expected:
            fail("DUPLICATE_FILE_RECORD")
        expected.add(name)
        if file_info(bundle / name) != {k: entry[k] for k in ("size", "sha256")}:
            fail("CHECKSUM_MISMATCH")
    if not (bundle / "documents").is_dir() or tree_files(bundle) != expected:
        fail("FILE_SET_MISMATCH")
    metadata = read_json(bundle / "database-metadata.json")
    if set(metadata) != {"format", "created_at_utc", "image", "archive_sha256", "archive_bytes", "archive_entries", "host_pg_version", "schema_sha256", "data_sha256"}:
        fail("INVALID_DATABASE_METADATA")
    if (metadata["format"] != "postgres-custom" or metadata["image"] != "postgres:17"
            or metadata["host_pg_version"] != "17"
            or metadata["archive_sha256"] != manifest["database"]["sha256"]
            or metadata["archive_bytes"] != manifest["database"]["size"]):
        fail("DATABASE_METADATA_MISMATCH")
    integer(metadata["archive_entries"], minimum=1)
    for key in ("schema_sha256", "data_sha256"):
        if not isinstance(metadata[key], str) or not HEX.fullmatch(metadata[key]):
            fail("INVALID_DATABASE_FINGERPRINT")
    # Re-observe for changes, never use later pathname bytes as success evidence.
    # This is a checked observation, not a lock or a persistent snapshot guarantee.
    current_bytes, current_identity = json_snapshot(manifest_path)
    if current_identity != manifest_identity or current_bytes != manifest_bytes:
        fail("FILE_CHANGED")
    if not allow_stage and receipt != {"format": "f19-publication-v1", "backup_id": identity,
                                       "manifest_sha256": manifest_sha256}:
        fail("PUBLICATION_UNCONFIRMED")
    return _VerifiedManifest(manifest_bytes, manifest_sha256, identity)


def verify(bundle, *, allow_stage=False, provisional=False):
    """Public summary only; keep the verified raw snapshot internal."""
    snapshot = _verified_manifest(bundle, allow_stage=allow_stage, provisional=provisional)
    return {"backup_id": snapshot.backup_id, "integrity_verified": True,
            "consistency_evidence_recorded": True, "external_verified": False, "restore_verified": False,
            "manifest_sha256": snapshot.sha256}


def interrupted_service_plan(bundle):
    bundle = checked(bundle, directory=True)
    match = re.fullmatch(r"\.([0-9]{8}T[0-9]{6}Z_[0-9a-f]{32})\.incomplete", bundle.name)
    if not match:
        fail("INVALID_INCOMPLETE_BUNDLE")
    identity = match[1]
    if read_json(bundle / ".owner.json") != {"format": "f19-owner-v1", "backup_id": identity}:
        fail("OWNER_MISMATCH")
    journal = read_json(bundle / "run-state.json")
    validate_execution(journal)
    if journal["backup_id"] != identity:
        fail("EXECUTION_STATE_MISMATCH")
    return {"backup_id": identity, "plan_type": "service_recovery_only", "data_restore_allowed": False,
            "bundle_integrity_verified": False, "restore_verified": False, "auto_recovery_enabled": False,
            "initial_api_state": journal["api_initial_state"], "stop_intent_recorded": journal["stop_intent"],
            "stop_owned_recorded": journal["stop_owned"], "last_api_healthcheck_success": journal["api_healthcheck_success"],
            "steps": ["operator_verify_recorded_api_identity_and_this_run_stop_ownership",
                      "do_not_start_an_api_that_was_initially_stopped",
                      "request_explicit_approval_before_any_service_action",
                      "confirm_api_health_and_preserve_failed_backup_for_investigation"]}


def restore_plan(bundle):
    if Path(bundle).name.endswith(".incomplete"):
        return interrupted_service_plan(bundle)
    result = verify(bundle)
    return {**result, "execution_performed": False,
            "recovery_scope": {"database": "present_restore_unverified",
                               "database_and_pdf": "present_restore_unverified", "monthly": "unconfirmed"},
            "steps": ["prepare_empty_isolated_database_and_pdf_directory", "verify_role_and_grant_setup",
                      "restore_database_custom_dump", "restore_all_documents_from_same_bundle",
                      "validate_active_and_historical_storage_keys_including_classpath_seed_rules",
                      "rebuild_nlp_from_database_and_original_pdfs", "test_auth_audit_history_and_measure_recovery_time"],
            "warning": "integrity_is_not_authenticity_or_a_successful_restore"}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    p = sub.add_parser("create")
    p.add_argument("--config", required=True, type=Path)
    for name in ("verify", "restore-plan"):
        p = sub.add_parser(name)
        p.add_argument("bundle", type=Path)
    args = parser.parse_args(argv)
    try:
        if args.action == "create":
            bundle = create(args.config)
            result = {"backup_id": bundle.name, "status": "local_complete"}
        elif args.action == "verify":
            result = verify(args.bundle)
        else:
            result = restore_plan(args.bundle)
        print(json.dumps(result, ensure_ascii=False, sort_keys=True))
        return 0
    except (Exception, KeyboardInterrupt) as error:
        code = error_code(error) if isinstance(error, BackupError) else "OPERATION_FAILED"
        print(json.dumps({"error": code, "success": False}), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())

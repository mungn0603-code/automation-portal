"""Metadata-only operational log diagnostics. No collector, rotation or deletion."""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import hmac
import json
import math
import os
from pathlib import Path
import re
import secrets
import shutil
import stat
import time

SERVICES = ("db", "api", "web", "nlp", "edge")
CORE = {"db", "api", "web"}
DAY = 86400
RETENTION_DAYS = 14
MARKER = ".ax-log-archive.json"
PURPOSE = "automation-portal-operational-log-archive"
MAX_OUTPUT = 65536
EXIT = {"ok": 0, "policy_gap": 1, "unknown": 2, "not_checked": 2,
        "disk_risk": 3, "disabled": 0}
NAME = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,120}\.(?:log|jsonl)(?:\.[0-9]{1,6})?(?:\.gz)?\Z")
PROJECT = re.compile(r"[a-z0-9][a-z0-9_-]{0,62}\Z")
FORBIDDEN = {".git", ".ssh", ".aws", ".codex", ".env", ".docker", "docker",
             "pgdata", "postgres", "postgresql", "models", "model-cache", "backups",
             "backup", "documents", "uploads", "pdf", "kb", "volumes", "containers", "overlay2"}
CODES = {
    "PATH_INVALID", "PATH_MISSING", "ACCESS_DENIED", "LINK_REFUSED", "PATH_CHANGED",
    "ROOT_UNSAFE", "OWNER_INVALID", "ENTRY_LIMIT", "DEADLINE", "NAME_REFUSED",
    "NESTED_DIRECTORY", "SPECIAL_FILE", "HARDLINK_REFUSED", "DEVICE_CHANGED",
    "FILE_CHANGED", "FUTURE_MTIME", "DISK_FAILED", "DISK_INVALID", "SCAN_FAILED",
    "PATH_RACE_GUARD_UNAVAILABLE",
}
UNVERIFIED = ["COLLECTION_CONTINUITY", "LOG_ENTRY_TIMESTAMPS", "RETENTION_ENFORCEMENT",
              "ACTIVE_WRITERS", "CLOSED_FILE_STATUS", "INCIDENT_HOLDS", "HOST_WIDE_DISK",
              "DOCKER_VM_DISK", "GROWTH_RATE"]


class CheckError(ValueError):
    """Only fixed reason codes cross this boundary."""


def require(condition, code):
    if not condition:
        raise CheckError(code)


def config_from(value):
    require(isinstance(value, dict) and set(value) <= {
        "schema_version", "project", "services", "disk", "max_entries", "deadline_seconds"}, "CONFIG_INVALID")
    require(type(value.get("schema_version")) is int and value["schema_version"] == 1, "CONFIG_INVALID")
    require(isinstance(value.get("project"), str) and PROJECT.fullmatch(value["project"]), "CONFIG_INVALID")
    entries = value.get("max_entries", 10000)
    timeout = value.get("deadline_seconds", 10)
    require(type(entries) is int and 1 <= entries <= 10000, "CONFIG_INVALID")
    require(type(timeout) is int and 1 <= timeout <= 60, "CONFIG_INVALID")
    disk = value.get("disk", {})
    require(isinstance(disk, dict) and set(disk) <= {"max_used_percent", "min_free_bytes"}, "CONFIG_INVALID")
    percent, free = disk.get("max_used_percent"), disk.get("min_free_bytes")
    require(percent is None or type(percent) in (int, float) and math.isfinite(percent)
            and 1 <= percent <= 100, "CONFIG_INVALID")
    require(free is None or type(free) is int and 0 <= free <= 2**63 - 1, "CONFIG_INVALID")
    services = value.get("services", {})
    require(isinstance(services, dict) and set(services) <= set(SERVICES), "CONFIG_INVALID")
    normalized = {}
    for name in SERVICES:
        item = services.get(name, {})
        require(isinstance(item, dict) and set(item) <= {
            "enabled", "required", "storage", "driver", "date_rotation", "retention_days",
            "max_file_bytes", "max_files", "incident_hold"}, "CONFIG_INVALID")
        row = {"enabled": name in CORE, "required": name in CORE,
               "storage": "unknown", "driver": "unknown", "date_rotation": "unknown",
               "retention_days": None, "max_file_bytes": None, "max_files": None,
               "incident_hold": False, **item}
        require(all(type(row[k]) is bool for k in ("enabled", "required", "incident_hold")), "CONFIG_INVALID")
        require(name not in CORE or row["enabled"] and row["required"], "CONFIG_INVALID")
        require(not row["required"] or row["enabled"], "CONFIG_INVALID")
        require(row["storage"] in ("unknown", "docker", "archive"), "CONFIG_INVALID")
        require(row["driver"] in ("unknown", "json-file", "local", "external"), "CONFIG_INVALID")
        require(row["date_rotation"] in ("unknown", "none", "daily"), "CONFIG_INVALID")
        for field, limit in (("retention_days", 3650), ("max_file_bytes", 2**63 - 1), ("max_files", 10000)):
            number = row[field]
            require(number is None or type(number) is int and 1 <= number <= limit, "CONFIG_INVALID")
        normalized[name] = row
    return {"schema_version": 1, "project": value["project"], "services": normalized,
            "disk": {"max_used_percent": percent, "min_free_bytes": free},
            "max_entries": entries, "deadline_seconds": timeout}


def no_remote_path(path):
    require(isinstance(path, (str, os.PathLike)), "PATH_INVALID")
    text = os.fspath(path)
    require(isinstance(text, str) and text and not text.startswith(("//", "\\\\"))
            and "\x00" not in text and ".." not in Path(text).parts, "PATH_INVALID")
    return Path(text).absolute()


def fingerprint(meta):
    return (meta.st_dev, meta.st_ino, meta.st_mode, meta.st_size,
            meta.st_mtime_ns, meta.st_ctime_ns, meta.st_nlink)


def no_links(path):
    for item in (*reversed(path.parents), path):
        info = item.lstat()
        require(not stat.S_ISLNK(info.st_mode) and not (
            getattr(info, "st_file_attributes", 0) & 0x400), "LINK_REFUSED")
    return path.lstat()


def json_value(raw):
    require(isinstance(raw, bytes) and len(raw) <= 32768, "CONFIG_INVALID")
    text = raw.decode("utf-8")
    depth, quoted, escaped = 0, False, False
    for char in text:
        if quoted:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                quoted = False
        elif char == '"':
            quoted = True
        elif char in "[{":
            depth += 1
            require(depth <= 64, "CONFIG_INVALID")
        elif char in "]}":
            depth -= 1
    def unique(pairs):
        out = {}
        for key, value in pairs:
            require(key not in out, "CONFIG_INVALID")
            out[key] = value
        return out
    return json.loads(raw.decode("utf-8"), object_pairs_hook=unique,
                      parse_constant=lambda _: (_ for _ in ()).throw(CheckError("CONFIG_INVALID")))


def read_config(path):
    try:
        path = no_remote_path(path)
        no_links(path)
        flags = os.O_RDONLY | getattr(os, "O_BINARY", 0) | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0)
        with os.fdopen(os.open(path, flags), "rb") as stream:
            meta = os.fstat(stream.fileno())
            require(stat.S_ISREG(meta.st_mode), "CONFIG_INVALID")
            raw = stream.read(32769)
            require(len(raw) <= 32768 and fingerprint(meta) == fingerprint(os.fstat(stream.fileno())), "CONFIG_INVALID")
        require(fingerprint(path.lstat()) == fingerprint(meta), "CONFIG_INVALID")
        return config_from(json_value(raw))
    except (OSError, UnicodeError, ValueError, RecursionError):
        raise CheckError("CONFIG_INVALID") from None


class Budget:
    def __init__(self, seconds, max_entries, clock=time.monotonic):
        self.clock, self.end, self.maximum, self.count = clock, clock() + seconds, max_entries, 0

    def check(self, entry=False):
        require(self.clock() < self.end, "DEADLINE")
        if entry:
            self.count += 1
            require(self.count <= self.maximum, "ENTRY_LIMIT")


class MetadataAdapter:
    """Pin POSIX directories; refuse archive access on unpinned platforms."""
    def __init__(self):
        self.root_fd = None
        self.root = None
        self.pinned = (
            os.name == "posix"
            and os.open in os.supports_dir_fd
            and os.stat in os.supports_dir_fd
            and os.stat in os.supports_follow_symlinks
            and os.scandir in os.supports_fd
            and all(hasattr(os, name) for name in
                    ("O_DIRECTORY", "O_NOFOLLOW", "fstat", "fstatvfs"))
        )
        self.before = None
        self.marker_before = None

    def open(self, path, project, budget):
        budget.check()
        require(self.pinned, "PATH_RACE_GUARD_UNAVAILABLE")
        require(isinstance(path, (str, os.PathLike)) and Path(path).is_absolute(), "PATH_INVALID")
        root = no_remote_path(path)
        parts = {p.casefold() for p in root.parts}
        require(root != Path(root.anchor) and not parts & FORBIDDEN, "ROOT_UNSAFE")
        if os.name == "posix":
            require(not any(root == Path(p) or Path(p) in root.parents
                            for p in ("/etc", "/proc", "/sys", "/dev", "/var/lib/docker", "/var/lib/containers")), "ROOT_UNSAFE")
        elif os.environ.get("WINDIR"):
            windows = Path(os.environ["WINDIR"]).absolute()
            require(root != windows and windows not in root.parents, "ROOT_UNSAFE")
        self.before = no_links(root)
        require(stat.S_ISDIR(self.before.st_mode), "ROOT_UNSAFE")
        self.root = root
        if self.pinned:
            self.root_fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            require(fingerprint(os.fstat(self.root_fd)) == fingerprint(self.before), "PATH_CHANGED")
        self.guard()
        # Only this tiny marker is read; no operational log contents are opened.
        marker = self.root / MARKER
        initial = marker.lstat() if not self.pinned else os.stat(MARKER, dir_fd=self.root_fd, follow_symlinks=False)
        require(stat.S_ISREG(initial.st_mode) and initial.st_nlink == 1 and initial.st_size <= 4096, "OWNER_INVALID")
        require(not getattr(initial, "st_file_attributes", 0) & 0x400, "LINK_REFUSED")
        flags = os.O_RDONLY | getattr(os, "O_BINARY", 0) | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0)
        descriptor = os.open(MARKER, flags, dir_fd=self.root_fd) if self.pinned else os.open(marker, flags)
        with os.fdopen(descriptor, "rb") as stream:
            require(fingerprint(os.fstat(stream.fileno())) == fingerprint(initial), "OWNER_INVALID")
            data = stream.read(4097)
            require(fingerprint(os.fstat(stream.fileno())) == fingerprint(initial), "OWNER_INVALID")
        require(len(data) <= 4096, "OWNER_INVALID")
        try:
            owner = json_value(data)
        except (ValueError, UnicodeError, RecursionError):
            raise CheckError("OWNER_INVALID") from None
        require(isinstance(owner, dict) and type(owner.get("schema_version")) is int and
                owner == {"schema_version": 1, "purpose": PURPOSE, "project": project}, "OWNER_INVALID")
        self.marker_before = initial
        with os.scandir(self.root_fd if self.pinned else root) as entries:
            for entry in entries:
                budget.check(entry=True)
                require(entry.name in (*SERVICES, MARKER), "ROOT_UNSAFE")
        self.guard()

    def guard(self):
        if self.marker_before is not None:
            marker = os.stat(MARKER, dir_fd=self.root_fd, follow_symlinks=False) if self.pinned else (self.root / MARKER).lstat()
            require(fingerprint(marker) == fingerprint(self.marker_before), "PATH_CHANGED")
        require(fingerprint(no_links(self.root)) == fingerprint(self.before), "PATH_CHANGED")
        if self.pinned:
            require(fingerprint(os.fstat(self.root_fd)) == fingerprint(self.before), "PATH_CHANGED")

    def scan(self, service, budget):
        self.guard()
        fd = None
        target = self.root / service
        before = os.stat(service, dir_fd=self.root_fd, follow_symlinks=False) if self.pinned else target.lstat()
        require(stat.S_ISDIR(before.st_mode) and not getattr(before, "st_file_attributes", 0) & 0x400, "LINK_REFUSED")
        require(before.st_dev == self.before.st_dev, "DEVICE_CHANGED")
        try:
            if self.pinned:
                fd = os.open(service, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=self.root_fd)
                require(fingerprint(os.fstat(fd)) == fingerprint(before), "PATH_CHANGED")
            snapshots = {}
            with os.scandir(fd if self.pinned else target) as entries:
                for entry in entries:
                    budget.check(entry=True)
                    require(NAME.fullmatch(entry.name) is not None, "NAME_REFUSED")
                    info = entry.stat(follow_symlinks=False)
                    self.valid_file(info, before)
                    snapshots[entry.name] = info
            # Re-enumerate and re-stat to detect replacement, append, creation or removal.
            seen = set()
            with os.scandir(fd if self.pinned else target) as entries:
                for entry in entries:
                    budget.check()
                    require(len(seen) < budget.maximum and entry.name in snapshots, "FILE_CHANGED")
                    info = entry.stat(follow_symlinks=False)
                    require(fingerprint(info) == fingerprint(snapshots[entry.name]), "FILE_CHANGED")
                    seen.add(entry.name)
            require(seen == set(snapshots), "FILE_CHANGED")
            after = os.stat(service, dir_fd=self.root_fd, follow_symlinks=False) if self.pinned else target.lstat()
            require(fingerprint(before) == fingerprint(after), "PATH_CHANGED")
            self.guard()
            return [{"identity": (name, *fingerprint(info)), "size": info.st_size,
                     "mtime": info.st_mtime, "allocated_hint": getattr(info, "st_blocks", None)}
                    for name, info in snapshots.items()]
        finally:
            if fd is not None:
                os.close(fd)

    @staticmethod
    def valid_file(info, parent):
        require(not stat.S_ISLNK(info.st_mode) and not getattr(info, "st_file_attributes", 0) & 0x400, "LINK_REFUSED")
        require(not stat.S_ISDIR(info.st_mode), "NESTED_DIRECTORY")
        require(stat.S_ISREG(info.st_mode), "SPECIAL_FILE")
        require(info.st_nlink == 1, "HARDLINK_REFUSED")
        require(info.st_dev == parent.st_dev, "DEVICE_CHANGED")

    def disk(self, budget):
        budget.check()
        self.guard()
        if self.pinned and hasattr(os, "fstatvfs"):
            value = os.fstatvfs(self.root_fd)
            total = value.f_blocks * value.f_frsize
            free = value.f_bavail * value.f_frsize
            used = (value.f_blocks - value.f_bfree) * value.f_frsize
        else:
            value = shutil.disk_usage(self.root)
            total, used, free = value.total, value.used, value.free
        self.guard()
        return {"total_bytes": total, "used_bytes": used, "free_bytes": free}

    def close(self):
        if self.root_fd is not None:
            os.close(self.root_fd)
            self.root_fd = None


def service_result(name, row):
    return {"enabled": row["enabled"], "required": row["required"],
            "status": "not_checked" if row["enabled"] else "disabled",
            "reasons": ["INSPECTION_NOT_APPROVED"] if row["enabled"] else ["EXPLICITLY_DISABLED"],
            "storage": row["storage"], "declared_driver": row["driver"], "driver_verified": False,
            "declared_policy": {k: row[k] for k in
                                ("date_rotation", "retention_days", "max_file_bytes", "max_files", "incident_hold")},
            "file_count": None, "logical_bytes": None, "allocated_hint_bytes": None,
            "oldest_mtime_utc": None, "oldest_log_timestamp": "unknown", "expired_mtime_count": None,
            "confidence": "unverified", "collection_verified": False, "retention_verified": False,
            "plan": {"mode": "proposal_only", "executable": False, "candidate_count": 0,
                     "candidate_logical_bytes": 0, "candidate_ids": [], "ids_truncated": False,
                     "blockers": ["CLOSED_FILES_UNVERIFIED", "COLLECTION_UNVERIFIED",
                                  "INCIDENT_HOLDS_UNVERIFIED", "REVALIDATION_REQUIRED"]}}


def evaluate_files(base, rows, policy, now, salt, service):
    require(isinstance(rows, list), "SCAN_FAILED")
    require(all(isinstance(r, dict) and type(r.get("size")) is int and r["size"] >= 0
                and type(r.get("mtime")) in (int, float) and math.isfinite(r["mtime"])
                and 0 <= r["mtime"] <= now for r in rows), "FUTURE_MTIME")
    cutoff = now - RETENTION_DAYS * DAY
    expired = [r for r in rows if r["mtime"] < cutoff]
    reasons = []
    if policy["date_rotation"] != "daily":
        reasons.append("DATE_ROTATION_UNCONFIRMED")
    if policy["retention_days"] != RETENTION_DAYS:
        reasons.append("RETENTION_POLICY_NOT_14_DAYS")
    if policy["max_file_bytes"] is None or policy["max_files"] is None:
        reasons.append("SIZE_ROTATION_UNCONFIGURED")
    if expired:
        reasons.append("EXPIRED_MTIME_PRESENT")
    if policy["max_file_bytes"] is not None and any(r["size"] > policy["max_file_bytes"] for r in rows):
        reasons.append("FILE_SIZE_LIMIT_EXCEEDED")
    if policy["max_files"] is not None and len(rows) > policy["max_files"]:
        reasons.append("FILE_COUNT_LIMIT_EXCEEDED")
    base.update(status="policy_gap" if reasons else "ok", reasons=reasons or ["METADATA_CONTRACT_MET"],
                file_count=len(rows), logical_bytes=sum(r["size"] for r in rows),
                allocated_hint_bytes=(sum(r["allocated_hint"] * 512 for r in rows)
                                      if all(type(r.get("allocated_hint")) is int for r in rows) else None),
                oldest_mtime_utc=(dt.datetime.fromtimestamp(min(r["mtime"] for r in rows), dt.timezone.utc).isoformat()
                                  if rows else None), expired_mtime_count=len(expired),
                confidence="metadata_snapshot")
    if not rows:
        base["status"] = "unknown"
        base["reasons"].append("EMPTY_ARCHIVE_COLLECTION_UNVERIFIED")
    if policy["incident_hold"]:
        base["plan"]["blockers"].append("INCIDENT_HOLD")
    else:
        base["plan"].update(candidate_count=len(expired),
                            candidate_logical_bytes=sum(r["size"] for r in expired),
                            candidate_ids=[hmac.new(salt, (service + repr(r["identity"])).encode(),
                                                    hashlib.sha256).hexdigest()[:24] for r in expired[:20]],
                            ids_truncated=len(expired) > 20)
    return base


def disk_result(raw, policy):
    require(isinstance(raw, dict) and set(raw) == {"total_bytes", "used_bytes", "free_bytes"}
            and all(type(v) is int and v >= 0 for v in raw.values())
            and raw["total_bytes"] > 0 and raw["used_bytes"] <= raw["total_bytes"]
            and raw["free_bytes"] <= raw["total_bytes"]
            and raw["used_bytes"] + raw["free_bytes"] <= raw["total_bytes"], "DISK_INVALID")
    percent = 100 * raw["used_bytes"] / raw["total_bytes"]
    reasons = []
    if policy["max_used_percent"] is not None and percent >= policy["max_used_percent"]:
        reasons.append("DISK_USAGE_THRESHOLD")
    if policy["min_free_bytes"] is not None and raw["free_bytes"] < policy["min_free_bytes"]:
        reasons.append("DISK_FREE_THRESHOLD")
    configured = any(v is not None for v in policy.values())
    return {**raw, "used_percent": round(percent, 3),
            "status": "disk_risk" if reasons else "ok" if configured else "unknown",
            "reasons": reasons or ["DISK_WITHIN_DECLARED_THRESHOLDS" if configured else "DISK_THRESHOLDS_UNCONFIGURED"],
            "scope": "archive_filesystem_only", "growth_bytes_per_day": None}


def report_template(project=None):
    now = dt.datetime.now(dt.timezone.utc).isoformat()
    return {"schema_version": 1, "scope": "metadata_and_declared_policy_only",
            "project": project, "started_at": now, "finished_at": now,
            "duration_ms": 0, "status": "not_checked", "exit_code": 2, "reason": None,
            "services": {}, "disk": {"status": "not_checked", "reasons": ["INSPECTION_NOT_APPROVED"]},
            "policy_applied": False, "rotation_executed": False, "deletion_executed": False,
            "retention_verified": False, "unverified": list(UNVERIFIED)}


def code_for(error):
    if isinstance(error, FileNotFoundError):
        return "PATH_MISSING"
    if isinstance(error, PermissionError):
        return "ACCESS_DENIED"
    if isinstance(error, CheckError) and str(error) in CODES:
        return str(error)
    return "SCAN_FAILED"


def diagnose(config, archive_root=None, inspect=False, adapter=None, clock=time.monotonic, now=None):
    started = clock()
    now = time.time() if now is None else now
    report = report_template(config["project"])
    report["services"] = {s: service_result(s, p) for s, p in config["services"].items()}
    if not inspect:
        return report
    budget = Budget(config["deadline_seconds"], config["max_entries"], clock)
    adapter = adapter or MetadataAdapter()
    salt = secrets.token_bytes(32)
    opened = False
    try:
        try:
            adapter.open(archive_root, config["project"], budget)
            opened = True
        except Exception as error:
            report["reason"] = code_for(error)
        for name, row in report["services"].items():
            if not row["enabled"]:
                continue
            policy = config["services"][name]
            if not opened:
                row.update(status="unknown", reasons=[report["reason"]])
            elif policy["storage"] != "archive":
                row.update(status="unknown", reasons=[
                    "LOG_LOCATION_UNKNOWN" if policy["storage"] == "unknown" else "DOCKER_DRIVER_NOT_OBSERVED"])
            else:
                try:
                    budget.check()
                    rows = adapter.scan(name, budget)
                    evaluate_files(row, rows, policy, now, salt, name)
                    if not adapter.pinned:
                        row.update(status="unknown", reasons=row["reasons"] + ["PATH_RACE_GUARD_UNAVAILABLE"],
                                   confidence="best_effort_metadata")
                except Exception as error:
                    row.update(status="unknown", reasons=[code_for(error)], confidence="unverified",
                               plan=service_result(name, policy)["plan"])
        if opened:
            final_check = False
            try:
                report["disk"] = disk_result(adapter.disk(budget), config["disk"])
                final_check = True
                budget.check()
                adapter.guard()
            except Exception as error:
                code = code_for(error)
                measured = report["disk"]
                report["disk"] = {"status": "unknown", "reasons": [code]}
                if "total_bytes" in measured:
                    # Preserve a prior risk observation without trusting a failed final check.
                    report["disk"]["unverified_observation"] = measured
                # Any failed final validation invalidates the complete proposal,
                # even when the failure maps to a generic I/O reason code.
                if final_check or code in ("PATH_MISSING", "PATH_CHANGED", "LINK_REFUSED",
                                           "ROOT_UNSAFE", "OWNER_INVALID", "DEADLINE"):
                    report["reason"] = code
                    for name, row in report["services"].items():
                        if row["enabled"] and row["storage"] == "archive":
                            row.update(status="unknown", reasons=[code], confidence="unverified",
                                       plan=service_result(name, config["services"][name])["plan"])
        else:
            report["disk"] = {"status": "unknown", "reasons": [report["reason"]]}
    finally:
        try:
            adapter.close()
        except Exception:
            report["reason"] = "RESOURCE_CLOSE_UNCERTAIN"
    states = [s["status"] for s in report["services"].values() if s["enabled"]] + [report["disk"]["status"]]
    report["status"] = ("unknown" if report["reason"] else "disk_risk" if "disk_risk" in states else
                        "policy_gap" if "policy_gap" in states else "unknown" if
                        any(s in ("unknown", "not_checked") for s in states) else "ok")
    report["exit_code"] = EXIT[report["status"]]
    report["finished_at"] = dt.datetime.now(dt.timezone.utc).isoformat()
    report["duration_ms"] = max(0, round((clock() - started) * 1000))
    return report


def render(report, format="json"):
    require(format in ("json", "text"), "CONFIG_INVALID")
    if format == "text":
        lines = [report["status"] + " (exit " + str(report["exit_code"]) + ")"]
        for name, row in report["services"].items():
            lines.append(name + ": " + row["status"] + " / " + ",".join(row["reasons"]))
        lines.append("disk: " + report["disk"]["status"] + " / " + ",".join(report["disk"]["reasons"]))
        observed = report["disk"].get("unverified_observation")
        if observed:
            lines.append("disk unverified observation: " + observed["status"] + " / " +
                         ",".join(observed["reasons"]))
        lines.append("Proposal only; collection, retention enforcement and deletion are unverified.")
        output = "\n".join(lines)
    else:
        output = json.dumps(report, ensure_ascii=False, allow_nan=False)
    require(len(output.encode("utf-8")) <= MAX_OUTPUT, "OUTPUT_LIMIT")
    return output


class SafeParser(argparse.ArgumentParser):
    def error(self, message):
        raise CheckError("CONFIG_INVALID")


def main(argv=None):
    parser = SafeParser(description=__doc__)
    parser.add_argument("--config", required=True)
    parser.add_argument("--archive-root")
    parser.add_argument("--inspect-local", action="store_true")
    parser.add_argument("--format", choices=("json", "text"), default="json")
    try:
        args = parser.parse_args(argv)
        config = read_config(args.config)
        report = diagnose(config, args.archive_root, args.inspect_local)
        print(render(report, args.format))
        return report["exit_code"]
    except (Exception, KeyboardInterrupt):
        report = report_template()
        report.update(status="unknown", exit_code=2, reason="CONFIG_OR_INSPECTION_FAILED")
        print(json.dumps(report))
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

"""Read-only filesystem capacity observations and notification proposals; no sender."""
from __future__ import annotations

import argparse
from fractions import Fraction
import hashlib
import json
import math
import os
from pathlib import Path
import re
import stat
import time

TARGETS = ("db", "pdf", "backup", "nlp_models", "nlp_data", "nlp_kb", "nlp_cache", "logs", "docker")
CORE = {"db", "pdf", "backup"}
STATES = {"normal", "warning", "critical", "unknown", "not_checked"}
EXIT = {"normal": 0, "warning": 1, "critical": 3, "unknown": 2, "not_checked": 2}
MAX_INT = 2**63 - 1
MAX_INPUT = 32768
MAX_OUTPUT = 65536
HEX = re.compile(r"[0-9a-f]{64}\Z")
CODES = {"PATH_INVALID", "PATH_MISSING", "ACCESS_DENIED", "PATH_CHANGED", "LINK_REFUSED",
         "PATH_GUARD_UNAVAILABLE", "DISK_INVALID", "DEADLINE", "DOCKER_VM_UNVERIFIED", "RESOURCE_CLOSE_FAILED", "IDENTITY_INVALID"}
POLICY_KEYS = {"warning_used_percent", "critical_used_percent", "warning_free_bytes", "critical_free_bytes"}


class MonitorError(ValueError):
    """Only fixed codes may be reported."""


def require(ok, code):
    if not ok:
        raise MonitorError(code)


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":"),
                                     allow_nan=False).encode()).hexdigest()


def local_path(value):
    require(isinstance(value, str) and 0 < len(value) <= 4096, "PATH_INVALID")
    require(not value.startswith(("//", "\\\\")) and "\x00" not in value
            and "://" not in value, "PATH_INVALID")
    path = Path(value)
    require(path.is_absolute() and ".." not in path.parts and len(path.parts) <= 64, "PATH_INVALID")
    require(path != Path(path.anchor), "PATH_INVALID")
    return path


def thresholds(value):
    require(isinstance(value, dict) and set(value) == POLICY_KEYS, "CONFIG_INVALID")
    wp, cp = value["warning_used_percent"], value["critical_used_percent"]
    wf, cf = value["warning_free_bytes"], value["critical_free_bytes"]
    require((wp is None) == (cp is None) and (wf is None) == (cf is None), "CONFIG_INVALID")
    require(wp is not None or wf is not None, "CONFIG_INVALID")
    if wp is not None:
        require(all(type(v) in (int, float) and 0 <= v <= 100 and math.isfinite(v)
                    for v in (wp, cp)) and wp < cp, "CONFIG_INVALID")
    if wf is not None:
        require(all(type(v) is int and 0 <= v <= MAX_INT for v in (wf, cf))
                and cf < wf, "CONFIG_INVALID")
    return dict(value)


def config_from(value):
    require(isinstance(value, dict) and set(value) <= {
        "schema_version", "monitor_id", "targets", "reminder_seconds", "deadline_seconds"}, "CONFIG_INVALID")
    require(type(value.get("schema_version")) is int and value["schema_version"] == 1, "CONFIG_INVALID")
    require(isinstance(value.get("monitor_id"), str)
            and re.fullmatch(r"[a-z0-9][a-z0-9_-]{0,62}", value["monitor_id"]), "CONFIG_INVALID")
    require("reminder_seconds" in value, "CONFIG_INVALID")
    reminder = value["reminder_seconds"]
    require(reminder is None or type(reminder) is int and 60 <= reminder <= 604800, "CONFIG_INVALID")
    seconds = value.get("deadline_seconds", 10)
    require(type(seconds) is int and 1 <= seconds <= 60, "CONFIG_INVALID")
    supplied = value.get("targets")
    require(isinstance(supplied, dict) and set(supplied) <= set(TARGETS), "CONFIG_INVALID")
    targets = {}
    for name in TARGETS:
        item = supplied.get(name, {})
        require(isinstance(item, dict) and set(item) <= {
            "required", "enabled", "scope", "path", "thresholds"}, "CONFIG_INVALID")
        row = {"required": name in CORE, "enabled": name in CORE or name in supplied,
               "scope": "docker_vm" if name == "docker" else "host",
               "path": None, "thresholds": None, **item}
        require(all(type(row[k]) is bool for k in ("required", "enabled")), "CONFIG_INVALID")
        require(row["enabled"] or not row["required"], "CONFIG_INVALID")
        require(row["scope"] in ("host", "docker_vm"), "CONFIG_INVALID")
        if row["path"] is not None:
            local_path(row["path"])
        if row["thresholds"] is not None:
            row["thresholds"] = thresholds(row["thresholds"])
        targets[name] = row
    return {"schema_version": 1, "monitor_id": value["monitor_id"], "targets": targets,
            "reminder_seconds": reminder, "deadline_seconds": seconds}


def json_value(raw):
    require(isinstance(raw, bytes) and len(raw) <= MAX_INPUT, "INPUT_INVALID")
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
            require(depth <= 64, "INPUT_INVALID")
        elif char in "]}":
            depth -= 1
    def unique(pairs):
        out = {}
        for key, val in pairs:
            require(key not in out, "INPUT_INVALID")
            out[key] = val
        return out
    return json.loads(text, object_pairs_hook=unique,
                      parse_constant=lambda _: (_ for _ in ()).throw(MonitorError("INPUT_INVALID")))


def read_json(path):
    """Explicit config/state only; never log contents or environment files."""
    path = local_path(path)
    for part in (*reversed(path.parents), path):
        meta = part.lstat()
        require(not stat.S_ISLNK(meta.st_mode)
                and not getattr(meta, "st_file_attributes", 0) & 0x400, "LINK_REFUSED")
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_BINARY", 0)
    with os.fdopen(os.open(path, flags), "rb") as stream:
        before = os.fstat(stream.fileno())
        require(stat.S_ISREG(before.st_mode) and before.st_nlink == 1
                and before.st_size <= MAX_INPUT, "INPUT_INVALID")
        raw = stream.read(MAX_INPUT + 1)
        after = os.fstat(stream.fileno())
    require((before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) ==
            (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns), "INPUT_INVALID")
    return json_value(raw)


class Budget:
    def __init__(self, seconds, clock=time.monotonic):
        self.clock, self.end = clock, clock() + seconds

    def check(self):
        require(self.clock() < self.end, "DEADLINE")


class LocalCapacityAdapter:
    """Directory metadata only. Pin every ancestor; no recursive enumeration."""
    @staticmethod
    def supported():
        return (os.name == "posix" and os.open in os.supports_dir_fd
                and os.stat in os.supports_dir_fd and os.stat in os.supports_follow_symlinks
                and all(hasattr(os, x) for x in ("O_NOFOLLOW", "O_DIRECTORY", "fstatvfs")))

    @staticmethod
    def identity(meta):
        return meta.st_dev, meta.st_ino, meta.st_mode

    def measure(self, path, budget):
        budget.check()
        require(self.supported(), "PATH_GUARD_UNAVAILABLE")
        path = local_path(path)
        require(not any(p in ("/proc", "/sys", "/dev") for p in
                        (str(path), *(str(a) for a in path.parents))), "PATH_INVALID")
        fds, chain = [], []
        try:
            root = os.open(path.anchor, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
            fds.append(root)
            for name in path.parts[1:]:
                budget.check()
                parent = fds[-1]
                before = os.stat(name, dir_fd=parent, follow_symlinks=False)
                require(stat.S_ISDIR(before.st_mode) and not stat.S_ISLNK(before.st_mode), "LINK_REFUSED")
                child = os.open(name, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=parent)
                fds.append(child)
                require(self.identity(os.fstat(child)) == self.identity(before), "PATH_CHANGED")
                chain.append((parent, name, child, self.identity(before)))
            budget.check()
            value = os.fstatvfs(fds[-1])
            again = os.fstatvfs(fds[-1])
            for parent, name, child, identity in chain:
                budget.check()
                current = os.stat(name, dir_fd=parent, follow_symlinks=False)
                require(self.identity(current) == identity == self.identity(os.fstat(child)), "PATH_CHANGED")
            validate_statvfs(value)
            validate_statvfs(again)
            fsid = getattr(value, "f_fsid", None)
            require(fsid is None or type(fsid) is int and 0 <= fsid <= MAX_INT, "IDENTITY_INVALID")
            require(fsid == getattr(again, "f_fsid", None), "PATH_CHANGED")
            require(value.f_blocks == again.f_blocks and value.f_frsize == again.f_frsize, "PATH_CHANGED")
            budget.check()
            raw = {"total_bytes": value.f_blocks * value.f_frsize,
                   "used_bytes": (value.f_blocks - value.f_bfree) * value.f_frsize,
                   "free_bytes": value.f_bavail * value.f_frsize}
            fs = (str(os.fstat(fds[-1]).st_dev), str(fsid)) if type(fsid) is int and fsid != 0 else None
            return raw, fs
        finally:
            failed = False
            for descriptor in reversed(fds):
                try:
                    os.close(descriptor)
                except OSError:
                    failed = True
            require(not failed, "RESOURCE_CLOSE_FAILED")


def validate_statvfs(value):
    """Validate native counters before arithmetic; bool is not a block count."""
    fields = [getattr(value, key, None) for key in ("f_blocks", "f_bfree", "f_bavail", "f_frsize")]
    require(all(type(v) is int and 0 <= v <= MAX_INT for v in fields), "DISK_INVALID")
    blocks, unused, available, fragment = fields
    require(fragment > 0 and blocks > 0 and available <= unused <= blocks, "DISK_INVALID")


def capacity(raw, policy):
    require(isinstance(raw, dict) and set(raw) == {"total_bytes", "used_bytes", "free_bytes"}
            and all(type(v) is int and 0 <= v <= MAX_INT for v in raw.values()), "DISK_INVALID")
    total, used, free = raw["total_bytes"], raw["used_bytes"], raw["free_bytes"]
    require(total > 0 and used <= total and free <= total and used + free <= total, "DISK_INVALID")
    policy = thresholds(policy)
    percent = 100 * used / total
    reasons, severity = [], "normal"
    for level in ("warning", "critical"):
        upper, lower = policy[level + "_used_percent"], policy[level + "_free_bytes"]
        # Compare the configured decimal threshold without rounding a byte ratio.
        threshold = Fraction(str(upper)) if upper is not None else None
        if threshold is not None and 100 * used * threshold.denominator >= total * threshold.numerator:
            reasons.append(level.upper() + "_USAGE")
            severity = level
        if lower is not None and free <= lower:
            reasons.append(level.upper() + "_FREE")
            severity = level
    return {**raw, "used_percent": round(percent, 3), "status": severity,
            "reasons": reasons or ["WITHIN_THRESHOLDS"]}


def aggregate(rows):
    active = [r for r in rows.values() if r["enabled"]]
    statuses = [r["status"] for r in active]
    if "critical" in statuses:
        return "critical"
    if "warning" in statuses:
        return "warning"
    if not active or any(s in ("unknown", "not_checked") for s in statuses):
        return "unknown"
    return "normal"


MAX_RISK_FILESYSTEMS = 16


def risk_summary(known, unidentified):
    """Highest unresolved risk; None attribution never inherits the last mount."""
    levels = {"warning": 1, "critical": 2}
    choices = list(known.values()) + ([unidentified] if unidentified else [])
    if not choices:
        return None, None
    level = max(choices, key=levels.__getitem__)
    sources = [fs for fs, risk in known.items() if risk == level]
    attribution = sources[0] if unidentified != level and len(sources) == 1 else None
    return level, attribution


def state_from(value):
    require(isinstance(value, dict) and set(value) == {
        "schema_version", "config_digest", "observed_at", "records"}, "STATE_INVALID")
    # v1 cannot distinguish a real risk attribution from the old inherited ID.
    # Never silently migrate or reset it, even if its current row says normal.
    require(type(value["schema_version"]) is int and value["schema_version"] == 2
            and isinstance(value["config_digest"], str) and HEX.fullmatch(value["config_digest"]), "STATE_INVALID")
    require(type(value["observed_at"]) is int and 0 <= value["observed_at"] <= MAX_INT, "STATE_INVALID")
    records = value["records"]
    require(isinstance(records, dict) and len(records) <= len(TARGETS), "STATE_INVALID")
    for key, row in records.items():
        require(isinstance(key, str) and HEX.fullmatch(key) and isinstance(row, dict)
                and set(row) == {"status", "last_risk", "last_generated_at", "counter", "filesystem_id",
                                "risk_filesystem_id", "known_risks", "unidentified_risk"}, "STATE_INVALID")
        require(row["status"] in STATES and row["last_risk"] in (None, "warning", "critical"), "STATE_INVALID")
        for field in ("filesystem_id", "risk_filesystem_id"):
            fs = row[field]
            require(fs is None or isinstance(fs, str) and HEX.fullmatch(fs), "STATE_INVALID")
        known, unidentified = row["known_risks"], row["unidentified_risk"]
        require(isinstance(known, dict) and len(known) <= MAX_RISK_FILESYSTEMS
                and all(isinstance(fs, str) and HEX.fullmatch(fs) and level in ("warning", "critical")
                        for fs, level in known.items())
                and unidentified in (None, "warning", "critical"), "STATE_INVALID")
        require((row["last_risk"], row["risk_filesystem_id"]) == risk_summary(known, unidentified), "STATE_INVALID")
        require(not known or row["filesystem_id"] is not None, "STATE_INVALID")
        require(row["status"] != "normal" or row["filesystem_id"] is not None, "STATE_INVALID")
        if row["status"] in ("warning", "critical"):
            require(unidentified is not None or known.get(row["filesystem_id"]) == row["status"], "STATE_INVALID")
            require(row["status"] != "critical" or row["last_risk"] == "critical", "STATE_INVALID")
        last = row["last_generated_at"]
        require(last is None or type(last) is int and 0 <= last <= value["observed_at"], "STATE_INVALID")
        require(type(row["counter"]) is int and 0 <= row["counter"] <= 2**31 - 1, "STATE_INVALID")
        require((last is None) == (row["counter"] == 0), "STATE_INVALID")
        require(row["last_risk"] is None or last is not None, "STATE_INVALID")
    return value


def transitions(groups, old, config_digest, now, reminder):
    """Pure proposals. Pending risk ownership and last mount are independent."""
    if old is None:
        previous, state_status = {}, "missing_initial"
    else:
        try:
            old = state_from(old)
            require(now >= old["observed_at"], "TIME_REVERSED")
        except (ValueError, TypeError):
            return [], None, "invalid_or_time_reversed"
        if old["config_digest"] != config_digest:
            if any(row["last_risk"] is not None for row in old["records"].values()):
                return [], None, "config_changed_with_unresolved_risk"
            previous, state_status = {}, "config_reset"
        else:
            if set(old["records"]) != set(groups):
                return [], None, "invalid_or_time_reversed"
            previous, state_status = old["records"], "loaded"
    events, records = [], {}
    for key, group in sorted(groups.items()):
        status, current_fs = group["status"], group["filesystem_id"]
        before = previous.get(key)
        changed = bool(before and before["filesystem_id"] and current_fs
                       and before["filesystem_id"] != current_fs)
        counter = before["counter"] if before else 0
        generated = before["last_generated_at"] if before else None
        known = dict(before["known_risks"]) if before else {}
        unidentified = before["unidentified_risk"] if before else None
        risk_before = known.get(current_fs) if current_fs else unidentified
        kind = None
        if status == "unknown":
            if before is None or before["status"] != "unknown":
                kind = "inspection_failed"
            elif reminder is not None and generated is not None and now - generated >= reminder:
                kind = "inspection_failed_reminder"
        elif status == "not_checked":
            pass
        elif status == "normal":
            if current_fs is not None and current_fs in known:
                # Clear this identified filesystem only; other/anonymous risks remain.
                del known[current_fs]
                kind = "recovered"
            elif known or unidentified:
                if before is None or before["status"] != "normal":
                    kind = "recovery_unverified"
            elif before and before["status"] == "unknown":
                kind = "inspection_resumed"
        else:
            if before and before["status"] == "unknown":
                kind = "risk_resumed"
            elif risk_before is None:
                kind = "initial_risk"
            elif risk_before != status and (current_fs is not None or status == "critical"):
                kind = "escalated" if status == "critical" else "eased"
            elif reminder is not None and generated is not None and now - generated >= reminder:
                kind = "reminder"
            if current_fs is None:
                # Unidentified critical cannot be downgraded or resolved by a later mount.
                unidentified = "critical" if "critical" in (unidentified, status) else "warning"
            else:
                known[current_fs] = status
        if len(known) > MAX_RISK_FILESYSTEMS:
            return [], None, "invalid_or_time_reversed"
        last_risk, risk_fs = risk_summary(known, unidentified)
        if changed:
            kind = "storage_changed"
        if kind:
            if counter == 2**31 - 1:
                return [], None, "invalid_or_time_reversed"
            counter += 1
            generated = now
            events.append({"event_id": digest([config_digest, key, counter, kind, status, current_fs, now]),
                           "kind": kind, "status": status, "target_ids": sorted(group["targets"]),
                           "generated_at": now, "last_confirmed_risk": last_risk,
                           "recovery_filesystem_id": current_fs if kind == "recovered" else None,
                           "unresolved_unidentified_risk": unidentified,
                           "unresolved_known_risk_count": len(known),
                           "delivery_verified": False, "plan": "not_sent_no_sender"})
        records[key] = {"status": status, "last_risk": last_risk,
                        "last_generated_at": generated, "counter": counter,
                        "filesystem_id": current_fs or (before["filesystem_id"] if before else None),
                        "risk_filesystem_id": risk_fs, "known_risks": known,
                        "unidentified_risk": unidentified}
    return events, {"schema_version": 2, "config_digest": config_digest,
                    "observed_at": now, "records": records}, state_status


def report_template():
    return {"schema_version": 1, "scope": "filesystem_capacity_observations_only",
            "status": "not_checked", "exit_code": 2, "reason": None, "observed_at": None,
            "monitor_id": None,
            "targets": {}, "filesystem_groups": [], "capacity_total_bytes": None,
            "events": [], "next_state": None, "state_status": "not_checked",
            "notification_sent": False, "cleanup_executed": False,
            "unverified": ["PHYSICAL_CAPACITY_INDEPENDENCE", "APFS_SHARED_SPACE",
                           "DOCKER_VM_CAPACITY", "DELIVERY", "ATOMIC_STATE_PERSISTENCE",
                           "SCHEDULING", "MACOS_ARM64_RUNTIME"]}


def error_code(error):
    if isinstance(error, FileNotFoundError):
        return "PATH_MISSING"
    if isinstance(error, PermissionError):
        return "ACCESS_DENIED"
    if isinstance(error, MonitorError) and str(error) in CODES:
        return str(error)
    return "INSPECTION_FAILED"


def monitor(config, old=None, execute=False, adapter=None, now=None, clock=time.monotonic):
    config = config_from(config)
    report = report_template()
    report["monitor_id"] = config["monitor_id"]
    report["targets"] = {
        name: {"enabled": row["enabled"], "required": row["required"], "scope": row["scope"],
               "status": "not_checked", "reasons": ["INSPECTION_NOT_APPROVED" if row["enabled"] else "DISABLED"],
               "thresholds": row["thresholds"], "capacity": None, "filesystem_id": None,
               "identity_confidence": "unverified", "observed_at": None}
        for name, row in config["targets"].items()}
    if not execute:
        return report
    now = int(time.time()) if now is None else now
    require(type(now) is int and 0 <= now <= MAX_INT, "TIME_INVALID")
    report["observed_at"] = now
    budget = Budget(config["deadline_seconds"], clock)
    adapter = adapter or LocalCapacityAdapter()
    groups, filesystems = {}, {}
    config_key = digest(config)
    for name, policy in config["targets"].items():
        row = report["targets"][name]
        if not row["enabled"]:
            continue
        row["observed_at"] = now
        try:
            budget.check()
            require(policy["scope"] != "docker_vm", "DOCKER_VM_UNVERIFIED")
            require(policy["path"] is not None and policy["thresholds"] is not None, "TARGET_NOT_CONFIGURED")
            raw, identity = adapter.measure(policy["path"], budget)
            budget.check()
            observation = capacity(raw, policy["thresholds"])
            row.update(status=observation["status"], reasons=observation["reasons"], capacity=observation)
            identity_valid = (isinstance(identity, tuple) and len(identity) == 2
                              and all(isinstance(v, str) and 0 < len(v) <= 128 for v in identity))
            if identity_valid:
                fs = digest([config["monitor_id"], identity])
                row.update(filesystem_id=fs, identity_confidence="device_and_fsid_observed")
                filesystems.setdefault(fs, []).append(name)
            else:
                # Preserve observed risk, but unidentified storage cannot pass as normal.
                row["reasons"] = [*row["reasons"], "IDENTITY_INVALID"]
                if row["status"] == "normal":
                    row["status"] = "unknown"
        except Exception as error:
            code = str(error) if isinstance(error, MonitorError) and str(error) == "TARGET_NOT_CONFIGURED" else error_code(error)
            row.update(status="unknown", reasons=[code], capacity=None, filesystem_id=None,
                       identity_confidence="unverified")
        # Capacity grouping and alert ownership differ: target state survives an unknown
        # measurement without merging unrelated stores or declaring a false recovery.
        key = digest([config["monitor_id"], name])
        groups[key] = {"targets": [name], "status": row["status"],
                       "filesystem_id": row["filesystem_id"]}
    report["filesystem_groups"] = [{"filesystem_id": key, "target_ids": sorted(names),
                                    "physical_independence_verified": False}
                                   for key, names in sorted(filesystems.items())]
    report["status"] = aggregate(report["targets"])
    report["events"], report["next_state"], report["state_status"] = transitions(
        groups, old, config_key, now, config["reminder_seconds"])
    if report["state_status"] in ("invalid_or_time_reversed", "config_changed_with_unresolved_risk"):
        report["reason"] = "STATE_UNTRUSTED"
        if report["status"] == "normal":
            report["status"] = "unknown"
    if (report["status"] == "normal" and report["next_state"] is not None
            and any(row["last_risk"] is not None for row in report["next_state"]["records"].values())):
        report.update(status="unknown", reason="UNRESOLVED_STORAGE_RISK")
    report["exit_code"] = EXIT[report["status"]]
    return report


def render(report):
    text = json.dumps(report, ensure_ascii=False, allow_nan=False)
    require(len(text.encode("utf-8")) <= MAX_OUTPUT, "OUTPUT_LIMIT")
    return text


class SafeParser(argparse.ArgumentParser):
    def error(self, message):
        raise MonitorError("ARGUMENT_INVALID")


def main(argv=None):
    parser = SafeParser(description=__doc__)
    parser.add_argument("--config", required=True)
    parser.add_argument("--state")
    parser.add_argument("--inspect-local", action="store_true")
    try:
        args = parser.parse_args(argv)
        config = config_from(read_json(args.config))
        old = None
        if args.inspect_local and args.state:
            try:
                old = read_json(args.state)
            except FileNotFoundError:
                old = None
            except Exception:
                old = {}  # Never silently reset a corrupt state to first-run success.
        report = monitor(config, old, args.inspect_local)
        print(render(report))
        return report["exit_code"]
    except (Exception, KeyboardInterrupt):
        report = report_template()
        report.update(status="unknown", exit_code=2, reason="CONFIG_OR_INSPECTION_FAILED")
        print(json.dumps(report))
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

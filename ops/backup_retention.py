"""F19-3C synthetic retention proposals. No operational inventory or deletion."""
from __future__ import annotations

import argparse
import copy
import datetime as dt
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import time

_spec = importlib.util.spec_from_file_location("retention_external", Path(__file__).with_name("backup_external.py"))
e = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(e)
b = e.b
DAY = 86400
KST = dt.timezone(dt.timedelta(hours=9))
MAX_ITEMS = 256
MAX_INPUT = 2 * 1024 * 1024
MAX_MANIFEST = 65536
MAX_RECEIPT = 16384
MAX_OUTPUT = 262144
MAX_DETAILS = 128
MAX_INT = 2**63 - 1
HEX = re.compile(r"[0-9a-f]{64}\Z")
MONTH = re.compile(r"[0-9]{4}-(?:0[1-9]|1[0-2])\Z")
CHECKS = {"encryption", "remote_upload", "remote_integrity", "restore", "consistency"}
POLICY_KEYS = {"format", "external_db_days", "external_pdf_days", "monthly_months",
               "local_days", "min_complete_sets", "monthly_rule", "monthly_window",
               "monthly_full_set", "first_day_fallback", "time_basis", "ttl_seconds"}
CODES = {"INPUT_INVALID", "POLICY_INVALID", "TIME_INVALID", "TIME_REVERSED",
         "STATE_INVALID", "STATE_CHANGED_POLICY", "CATALOG_INVALID", "CATALOG_INCOMPLETE",
         "DUPLICATE_COMPONENT", "MANIFEST_INVALID", "PUBLICATION_INVALID", "FILE_MISMATCH",
         "RECEIPT_INVALID", "SIMULATION_ONLY", "LIMIT_EXCEEDED", "DEADLINE", "CANCELLED",
         "INVENTORY_CHANGED", "LOCK_UNVERIFIED", "BUSY", "MONTHLY_STATE_CONFLICT",
         "ADAPTER_UNAVAILABLE", "PLAN_INVALID", "PLAN_EXPIRED", "OBSERVATION_CHANGED"}


class RetentionError(ValueError):
    """Fixed diagnostic code only."""


def require(ok, code):
    if not ok:
        raise RetentionError(code)


def encoded(value):
    try:
        return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"),
                          allow_nan=False).encode("utf-8")
    except (ValueError, TypeError, RecursionError, UnicodeError):
        raise RetentionError("INPUT_INVALID") from None


def seal(value):
    return hashlib.sha256(encoded(value)).hexdigest()


def bounded(value, limit):
    require(len(encoded(value)) <= limit, "LIMIT_EXCEEDED")
    return value


def json_value(raw, limit=MAX_INPUT):
    require(isinstance(raw, bytes) and len(raw) <= limit, "LIMIT_EXCEEDED")
    try:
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
                require(depth <= 48, "LIMIT_EXCEEDED")
            elif char in "]}":
                depth -= 1
        def unique(pairs):
            result = {}
            for key, value in pairs:
                require(key not in result, "INPUT_INVALID")
                result[key] = value
            return result
        return json.loads(text, object_pairs_hook=unique,
                          parse_constant=lambda _: (_ for _ in ()).throw(RetentionError("INPUT_INVALID")))
    except (UnicodeError, ValueError, TypeError, RecursionError):
        raise RetentionError("INPUT_INVALID") from None


def timestamp(value):
    require(isinstance(value, str) and len(value) <= 40, "TIME_INVALID")
    try:
        parsed = dt.datetime.fromisoformat(value)
        require(parsed.tzinfo is not None and parsed.utcoffset() is not None, "TIME_INVALID")
        require(2000 <= parsed.year <= 9998, "TIME_INVALID")
        return parsed.astimezone(dt.timezone.utc)
    except (ValueError, OverflowError):
        raise RetentionError("TIME_INVALID") from None


def policy_from(value):
    require(isinstance(value, dict) and set(value) == POLICY_KEYS, "POLICY_INVALID")
    require(value["format"] == "f19-retention-policy-v1", "POLICY_INVALID")
    for key, expected in (("external_db_days", 14), ("external_pdf_days", 7), ("monthly_months", 6)):
        require(type(value[key]) is int and value[key] == expected, "POLICY_INVALID")
    require(value["local_days"] is None or type(value["local_days"]) is int and value["local_days"] == 7,
            "POLICY_INVALID")
    minimum = value["min_complete_sets"]
    require(minimum is None or type(minimum) is int and 2 <= minimum <= 100, "POLICY_INVALID")
    require(value["monthly_rule"] in (None, "first_qualified_kst")
            and value["monthly_window"] in (None, "current_and_previous_five")
            and value["time_basis"] in (None, "latest_completion"), "POLICY_INVALID")
    require(value["monthly_full_set"] is None or type(value["monthly_full_set"]) is bool
            and value["monthly_full_set"], "POLICY_INVALID")
    require(value["first_day_fallback"] is None or type(value["first_day_fallback"]) is bool, "POLICY_INVALID")
    require(type(value["ttl_seconds"]) is int and 1 <= value["ttl_seconds"] <= 3600, "POLICY_INVALID")
    return copy.deepcopy(value)


def policy_confirmed(policy):
    return all(policy[k] is not None for k in
               ("min_complete_sets", "monthly_rule", "monthly_window",
                "monthly_full_set", "first_day_fallback", "time_basis"))


class Budget:
    def __init__(self, clock=time.monotonic, cancelled=lambda: False):
        self.clock, self.end, self.cancelled = clock, clock() + 10, cancelled

    def check(self):
        require(self.cancelled() is False, "CANCELLED")
        require(self.clock() < self.end, "DEADLINE")


class InventoryAdapter:
    """No filesystem enumeration, Drive session or operational implementation."""
    mode = "disabled"

    def snapshot(self, budget):
        raise RetentionError("ADAPTER_UNAVAILABLE")


class SyntheticInventory(InventoryAdapter):
    """Untrusted input for policy simulation; cannot confer operational authority."""
    mode = "synthetic"

    def __init__(self, value):
        self.value = copy.deepcopy(value)

    def snapshot(self, budget):
        budget.check()
        return copy.deepcopy(self.value)


def read_input(path):
    """Explicit metadata input only; reuse existing F19 link/handle checks."""
    require(isinstance(path, str) and Path(path).is_absolute()
            and not path.startswith(("//", "\\\\")) and ".." not in Path(path).parts, "INPUT_INVALID")
    try:
        with b.reader(Path(path)) as stream:
            before = os.fstat(stream.fileno())
            require(before.st_size <= MAX_INPUT, "LIMIT_EXCEEDED")
            raw = stream.read(MAX_INPUT + 1)
            after = os.fstat(stream.fileno())
            require(b.signature(before) == b.signature(after), "INPUT_INVALID")
        return json_value(raw)
    except RetentionError:
        raise
    except Exception:
        raise RetentionError("INPUT_INVALID") from None


def catalog_from(value, now, policy):
    bounded(value, MAX_INPUT)
    keys = {"format", "mode", "observed_at", "generation", "owner_token", "lock_owned",
            "complete", "pages_complete", "busy", "disk_risk", "items"}
    require(isinstance(value, dict) and set(value) == keys
            and value["format"] == "f19-retention-catalog-v1", "CATALOG_INVALID")
    require(value["mode"] == "synthetic", "SIMULATION_ONLY")
    for key in ("complete", "pages_complete", "lock_owned", "busy", "disk_risk"):
        require(type(value[key]) is bool, "CATALOG_INVALID")
    for key in ("generation", "owner_token"):
        require(isinstance(value[key], str) and HEX.fullmatch(value[key]), "CATALOG_INVALID")
    observed = timestamp(value["observed_at"])
    require(observed <= now and (now - observed).total_seconds() <= policy["ttl_seconds"], "TIME_INVALID")
    require(isinstance(value["items"], list) and len(value["items"]) <= MAX_ITEMS, "LIMIT_EXCEEDED")
    return value


def catalog_digest(value):
    """Catalog and per-object listing order do not change the observed inventory."""
    normalized = copy.deepcopy(value)
    for row in normalized["items"]:
        if isinstance(row, dict):
            for key in ("kinds", "files", "receipts", "ciphertexts"):
                if isinstance(row.get(key), list):
                    row[key] = sorted(row[key], key=encoded)
    normalized["items"] = sorted(normalized["items"], key=encoded)
    return seal(normalized)


def file_record(value):
    try:
        b.record(value)
    except Exception:
        raise RetentionError("FILE_MISMATCH") from None
    require(type(value["size"]) is int and 0 <= value["size"] <= MAX_INT, "FILE_MISMATCH")


def item_from(value, now, budget):
    budget.check()
    keys = {"location", "kinds", "object_id", "manifest_json", "publication", "verification",
            "files", "receipts", "ciphertexts", "completed_at", "published_at",
            "external_completed_at", "checks", "operator_hold"}
    require(isinstance(value, dict) and set(value) == keys, "MANIFEST_INVALID")
    require(value["location"] in ("local", "external"), "MANIFEST_INVALID")
    require(isinstance(value["kinds"], list) and value["kinds"]
            and all(k in e.KINDS for k in value["kinds"])
            and len(set(value["kinds"])) == len(value["kinds"]), "MANIFEST_INVALID")
    require(isinstance(value["object_id"], str) and HEX.fullmatch(value["object_id"]), "MANIFEST_INVALID")
    require(type(value["operator_hold"]) is bool, "MANIFEST_INVALID")
    require(isinstance(value["manifest_json"], str) and len(value["manifest_json"]) <= MAX_MANIFEST,
            "MANIFEST_INVALID")
    raw = value["manifest_json"].encode("utf-8")
    manifest = json_value(raw, MAX_MANIFEST)
    require(isinstance(manifest, dict) and manifest.get("format") == "f19-bundle-v1", "MANIFEST_INVALID")
    # Do not reimplement b.verify: consume its exact projection, plus serialized
    # Manifest/Publication and observed data records, in a synthetic catalog.
    required_manifest = {"format", "backup_id", "created_at_utc", "source", "tool", "database",
                         "database_metadata", "documents", "consistency", "excluded", "status",
                         "license_review_complete", "policy", "execution"}
    require(set(manifest) == required_manifest, "MANIFEST_INVALID")
    identity = manifest["backup_id"]
    require(isinstance(identity, str) and b.ID.fullmatch(identity), "MANIFEST_INVALID")
    digest = hashlib.sha256(raw).hexdigest()
    expected_verification = {"backup_id": identity, "integrity_verified": True,
                             "consistency_evidence_recorded": True, "external_verified": False,
                             "restore_verified": False, "manifest_sha256": digest}
    require(value["verification"] == expected_verification
            and all(type(value["verification"].get(k)) is bool for k in
                    ("integrity_verified", "consistency_evidence_recorded", "external_verified", "restore_verified")),
            "MANIFEST_INVALID")
    require(manifest["status"] == b.states(complete=True, consistent=True)
            and all(type(v) is bool for v in manifest["status"].values())
            and manifest["consistency"].get("verified") is True
            and manifest["license_review_complete"] is False, "MANIFEST_INVALID")
    try:
        b.validate_execution(manifest["execution"])
    except Exception:
        raise RetentionError("MANIFEST_INVALID") from None
    execution = manifest["execution"]
    required = ("db_dump_success", "pdf_copy_success", "api_shutdown_verified", "consistency_verified",
                "api_restart_success", "api_healthcheck_success", "local_integrity_verified")
    require(execution["backup_id"] == identity and execution["phase"] == "complete"
            and all(execution[k] is True for k in required)
            and execution["external_verified"] is False and execution["restore_verified"] is False
            and execution["backup_error"] is None and execution["recovery_error"] is None,
            "MANIFEST_INVALID")
    require(execution["api_initial_state"] == "running"
            and execution["stop_intent"] is True and execution["stop_owned"] is True
            and execution["api_exit_code"] in (0, 143) and execution["api_oom_killed"] is False
            and execution["api_forced"] is False and execution["api_stop_reason"] == "requested_sigterm"
            and all(execution[k] is True for k in
                    ("http_drained", "background_drained", "other_writers_fenced", "shutdown_policy_verified"))
            and execution["api_id"] is not None and execution["shutdown_evidence_id"] is not None
            and execution["api_downtime_seconds"] is not None and execution["total_seconds"] is not None,
            "MANIFEST_INVALID")
    require(value["publication"] == {"format": "f19-publication-v1", "backup_id": identity,
                                    "manifest_sha256": digest}, "PUBLICATION_INVALID")
    created = timestamp(manifest["created_at_utc"])
    completed, published = timestamp(value["completed_at"]), timestamp(value["published_at"])
    external = None if value["external_completed_at"] is None else timestamp(value["external_completed_at"])
    require(created <= completed <= published <= now and (external is None or published <= external <= now),
            "TIME_INVALID")
    # Stable completion observations, not current read/check time or file mtime.
    anchor = max(published, external or published)
    records = [manifest["database"], manifest["database_metadata"], *manifest["documents"]]
    require(isinstance(manifest["documents"], list) and len(records) <= 1024, "LIMIT_EXCEEDED")
    expected = {}
    for record in records:
        file_record(record)
        require(record["path"] not in expected, "FILE_MISMATCH")
        expected[record["path"]] = record
    require(manifest["database"]["path"] == "database.dump"
            and manifest["database_metadata"]["path"] == "database-metadata.json", "FILE_MISMATCH")
    for record in manifest["documents"]:
        parts = record["path"].split("/")
        require(len(parts) == 2 and parts[0] == "documents" and b.PDF.fullmatch(parts[1]), "FILE_MISMATCH")
    require(isinstance(value["files"], list) and len(value["files"]) == len(expected), "FILE_MISMATCH")
    observed = {}
    for record in value["files"]:
        file_record(record)
        require(record["path"] not in observed, "FILE_MISMATCH")
        observed[record["path"]] = record
    require(observed == expected, "FILE_MISMATCH")
    require(isinstance(value["checks"], dict) and set(value["checks"]) == CHECKS
            and all(type(v) is bool for v in value["checks"].values()), "RECEIPT_INVALID")
    require(isinstance(value["receipts"], list) and len(value["receipts"]) <= 2
            and isinstance(value["ciphertexts"], list) and len(value["ciphertexts"]) <= 2, "RECEIPT_INVALID")
    ciphertexts = {}
    for cipher in value["ciphertexts"]:
        require(isinstance(cipher, dict) and set(cipher) == {"kind", "size", "sha256"}
                and cipher["kind"] in e.KINDS and cipher["kind"] not in ciphertexts, "RECEIPT_INVALID")
        file_record({"path": "payload.age", "size": cipher["size"], "sha256": cipher["sha256"]})
        ciphertexts[cipher["kind"]] = cipher
    receipt_kinds = set()
    for receipt in value["receipts"]:
        bounded(receipt, MAX_RECEIPT)
        require(isinstance(receipt, dict) and set(receipt) ==
                {"format", "backup_id", "run_id", "kind", "source_manifest_sha256", "ciphertext",
                 "mode", "crypto", "status"}, "RECEIPT_INVALID")
        kind = receipt["kind"]
        require(kind in e.KINDS and kind not in receipt_kinds and kind in ciphertexts, "RECEIPT_INVALID")
        receipt_kinds.add(kind)
        require(receipt["format"] == "f19-external-v1" and receipt["backup_id"] == identity
                and receipt["source_manifest_sha256"] == digest and receipt["mode"] == "synthetic"
                and receipt["crypto"] == "mock" and isinstance(receipt["run_id"], str)
                and re.fullmatch(r"[0-9a-f]{32}", receipt["run_id"]), "RECEIPT_INVALID")
        require(receipt["status"] == e.states(copied=True)
                and all(type(v) is bool for v in receipt["status"].values()), "RECEIPT_INVALID")
        require(receipt["ciphertext"] == {"filename": identity + "-" + kind + ".age",
                                         "size": ciphertexts[kind]["size"], "sha256": ciphertexts[kind]["sha256"]},
                "RECEIPT_INVALID")
    external_ok = (set(value["kinds"]) <= receipt_kinds and external is not None
                   and all(value["checks"].values()))
    return {"backup_key": seal(identity), "manifest_sha256": digest, "location": value["location"],
            "kinds": value["kinds"], "object_key": seal(value["object_id"]), "anchor": anchor,
            "completed_at": completed.isoformat(), "published_at": published.isoformat(),
            "external_completed_at": external.isoformat() if external is not None else None,
            "created": created, "month": created.astimezone(KST).strftime("%Y-%m"),
            "day": created.astimezone(KST).day, "external_ok": external_ok,
            "operator_hold": value["operator_hold"]}


def month_index(month):
    require(isinstance(month, str) and MONTH.fullmatch(month), "STATE_INVALID")
    year, number = map(int, month.split("-"))
    require(2000 <= year <= 9998, "STATE_INVALID")
    return year * 12 + number - 1


def prior_from(value, policy, now):
    if value is None:
        return {}, "missing_initial", {}
    require(isinstance(value, dict) and set(value) ==
            {"format", "policy_digest", "observed_at", "selections", "observations", "state_id"}, "STATE_INVALID")
    require(value["format"] == "f19-monthly-state-v1" and value["policy_digest"] == seal(policy),
            "STATE_CHANGED_POLICY")
    require(timestamp(value["observed_at"]) <= now, "TIME_REVERSED")
    require(value["state_id"] == seal({k: v for k, v in value.items() if k != "state_id"}), "STATE_INVALID")
    observations = value["observations"]
    require(isinstance(observations, dict) and len(observations) <= 512, "STATE_INVALID")
    for key, row in observations.items():
        require(isinstance(key, str) and HEX.fullmatch(key) and isinstance(row, dict)
                and set(row) == {"identity_digest", "external_completed_at"}
                and isinstance(row["identity_digest"], str) and HEX.fullmatch(row["identity_digest"]), "STATE_INVALID")
        require(row["external_completed_at"] is None
                or timestamp(row["external_completed_at"]) <= timestamp(value["observed_at"]), "STATE_INVALID")
    require(isinstance(value["selections"], dict) and len(value["selections"]) <= 120, "STATE_INVALID")
    for month, selected in value["selections"].items():
        month_index(month)
        require(month <= now.astimezone(KST).strftime("%Y-%m"), "STATE_INVALID")
        require(isinstance(selected, dict) and set(selected) == {"backup_key", "manifest_sha256"}
                and all(isinstance(v, str) and HEX.fullmatch(v) for v in selected.values()), "STATE_INVALID")
    return copy.deepcopy(value["selections"]), "loaded", copy.deepcopy(observations)


def template():
    return {"format": "f19-retention-plan-v1", "status": "not_checked", "exit_code": 2,
            "scope": "synthetic_only", "executable": False, "deletion_performed": False,
            "remote_upload_confirmed": False, "remote_integrity_verified": False,
            "external_verified": False, "restore_verified": False, "cryptographic_verification": False,
            "state_persistence_verified": False, "requires_revalidation": True,
            "operational_blockers": ["OPERATIONAL_ADAPTER_UNAVAILABLE", "UNTRUSTED_SYNTHETIC_EVIDENCE",
                                     "DELETE_EXECUTOR_NOT_IMPLEMENTED"],
            "blockers": [], "policy": None, "policy_confirmed": False, "inventory_complete": False,
            "inventory_fingerprint": None, "observed_at": None, "valid_until": None,
            "plan_id": None, "context_fingerprint": None, "counts": {}, "details": [], "details_truncated": False,
            "monthly": {}, "next_state": None, "state_status": "not_checked"}


def plan(policy, *, adapter=None, previous=None, now=None, simulate=False,
         clock=time.monotonic, cancelled=lambda: False):
    result = template()
    try:
        policy = policy_from(policy)
        result["policy"], result["policy_confirmed"] = policy, policy_confirmed(policy)
        if not simulate:
            return result
        require(adapter is not None and adapter.mode == "synthetic", "ADAPTER_UNAVAILABLE")
        instant = timestamp(now)
        result["observed_at"] = instant.isoformat()
        result["valid_until"] = (instant + dt.timedelta(seconds=policy["ttl_seconds"])).isoformat()
        timestamp(result["valid_until"])  # Refuse a TTL outside the supported date range.
        result["context_fingerprint"] = seal({"policy": policy, "previous": previous})
        budget = Budget(clock, cancelled)
        budget.check()
        snapshot = catalog_from(adapter.snapshot(budget), instant, policy)
        snapshot_digest = catalog_digest(snapshot)
        result["inventory_fingerprint"] = snapshot_digest
        result["inventory_complete"] = snapshot["complete"] and snapshot["pages_complete"]
        blockers = result["blockers"]
        if not result["inventory_complete"]:
            blockers.append("CATALOG_INCOMPLETE")
        if not snapshot["lock_owned"]:
            blockers.append("LOCK_UNVERIFIED")
        if snapshot["busy"]:
            blockers.append("BUSY")
        if not result["policy_confirmed"]:
            blockers.append("POLICY_UNCONFIRMED")
        selections, result["state_status"], observations = prior_from(previous, policy, instant)
        if previous is not None:
            require(timestamp(snapshot["observed_at"]) >= timestamp(previous["observed_at"]), "TIME_REVERSED")
        groups, objects, components, source_seals = {}, set(), {}, {}
        rows, completion_observations = [], {}
        for value in snapshot["items"]:
            row = item_from(value, instant, budget)
            require(row["object_key"] not in objects, "DUPLICATE_COMPONENT")
            objects.add(row["object_key"])
            completion = (row["completed_at"], row["published_at"])
            require(completion_observations.setdefault(row["backup_key"], completion) == completion, "OBSERVATION_CHANGED")
            prior_seal = source_seals.setdefault(row["backup_key"], row["manifest_sha256"])
            require(prior_seal == row["manifest_sha256"], "MANIFEST_INVALID")
            group_key = (row["location"], row["backup_key"])
            group = groups.setdefault(group_key, {"rows": [], "kinds": set(), "qualified": True,
                                                  "anchor": row["anchor"], "created": row["created"],
                                                  "month": row["month"], "manifest_sha256": row["manifest_sha256"]})
            require(group["manifest_sha256"] == row["manifest_sha256"], "MANIFEST_INVALID")
            for kind in row["kinds"]:
                key = (*group_key, kind)
                require(key not in components, "DUPLICATE_COMPONENT")
                observation_key = seal(key)
                stable = {k: row[k] for k in ("object_key", "manifest_sha256", "completed_at", "published_at")}
                entry = {"identity_digest": seal(stable), "external_completed_at": row["external_completed_at"]}
                old_entry = observations.get(observation_key)
                if old_entry:
                    require(old_entry["identity_digest"] == entry["identity_digest"]
                            and (old_entry["external_completed_at"] is None
                                 or old_entry["external_completed_at"] == entry["external_completed_at"]),
                            "OBSERVATION_CHANGED")
                observations[observation_key] = entry
                require(len(observations) <= 512, "LIMIT_EXCEEDED")
                components[key] = row
                group["kinds"].add(kind)
            group["qualified"] = group["qualified"] and row["external_ok"]
            group["anchor"] = max(group["anchor"], row["anchor"])
            group["rows"].append(row)
            rows.append(row)
        # Local receipts alone cannot prove that the external catalog retains a component.
        for key, row in components.items():
            if key[0] == "local":
                remote = components.get(("external", key[1], key[2]))
                if remote is None or not remote["external_ok"]:
                    row["external_ok"] = False
                else:
                    row["anchor"] = max(row["anchor"], remote["anchor"])
        for group in groups.values():
            group["qualified"] = all(row["external_ok"] for row in group["rows"])
            group["anchor"] = max(row["anchor"] for row in group["rows"])
        complete = {key: group for key, group in groups.items()
                    if group["qualified"] and group["kinds"] == set(e.KINDS)}
        current_month = instant.astimezone(KST).strftime("%Y-%m")
        current_index = month_index(current_month)
        qualified = {}
        for (location, key), group in complete.items():
            if location == "external":
                qualified.setdefault(group["month"], []).append((group["anchor"], group["created"], key, group["manifest_sha256"]))
        monthly_protected, late = set(), []
        for month in sorted(set(qualified) | set(selections)):
            candidates = sorted(qualified.get(month, []))
            if policy["first_day_fallback"] is False:
                candidates = [candidate for candidate in candidates if candidate[1].astimezone(KST).day == 1]
            selected = selections.get(month)
            if selected:
                require(any(key == selected["backup_key"] and sha == selected["manifest_sha256"]
                            for _, _, key, sha in candidates), "MONTHLY_STATE_CONFLICT")
                if candidates and candidates[0][2] != selected["backup_key"]:
                    late.append(month)
                    monthly_protected.add(candidates[0][2])
            elif candidates and result["policy_confirmed"]:
                _, created, key, sha = candidates[0]
                if created.astimezone(KST).day == 1 or policy["first_day_fallback"] is True:
                    selected = {"backup_key": key, "manifest_sha256": sha}
                    selections[month] = selected
            if selected and current_index - month_index(month) < 6:
                monthly_protected.add(selected["backup_key"])
        require(len(selections) <= 120, "LIMIT_EXCEEDED")
        if len(components) > MAX_DETAILS:
            blockers.append("DETAILS_LIMIT_REQUIRES_REVALIDATION")
        if current_month not in selections:
            blockers.append("CURRENT_MONTHLY_MISSING")
        # Missing historical selections are reported, never substituted by another month.
        window = [f"{(current_index-i)//12:04d}-{(current_index-i)%12+1:02d}" for i in range(6)]
        missing_months = [m for m in window if m not in selections]
        # A calendar rollover cannot retire old monthly recovery points while
        # replacement months are missing. Daily non-monthly candidates stay independent.
        if missing_months:
            monthly_protected.update(selected["backup_key"] for selected in selections.values())
        result["monthly"] = {"selections": selections, "missing_months": missing_months,
                             "late_candidate_conflicts": late, "persistence_verified": False}
        minimum_protected, latest = set(), set()
        for location in ("local", "external"):
            local_groups = [(key, group) for key, group in complete.items() if key[0] == location]
            if any(row["location"] == location for row in rows):
                minimum = policy["min_complete_sets"]
                if minimum is None or len(local_groups) < minimum:
                    blockers.append("MINIMUM_COMPLETE_SETS_UNCONFIRMED")
                elif minimum:
                    for key, _ in sorted(local_groups, key=lambda pair: (pair[1]["created"], pair[0][1]),
                                         reverse=True)[:minimum]:
                        minimum_protected.add(key)
            for kind in e.KINDS:
                choices = [(key, row) for key, row in components.items()
                           if key[0] == location and key[2] == kind and row["external_ok"]]
                if choices:
                    latest.add(max(choices, key=lambda pair: (pair[1]["created"], pair[0]))[0])
        counts = {"components": 0, "retained": 0, "expired": 0, "monthly_protected": 0,
                  "minimum_protected": 0, "candidate": 0, "blocked": 0}
        details = []
        for key, row in sorted(components.items()):
            budget.check()
            location, backup_key, kind = key
            days = policy["local_days"] if location == "local" else policy["external_" + kind + "_days"]
            expired = days is not None and instant - row["anchor"] > dt.timedelta(days=days)
            reasons = []
            if days is None:
                reasons.append("LOCAL_POLICY_UNCONFIRMED")
            if row["operator_hold"]:
                reasons.append("OPERATOR_HOLD")
            if not row["external_ok"]:
                reasons.append("EXTERNAL_OR_RESTORE_UNVERIFIED")
            if backup_key in monthly_protected:
                reasons.append("MONTHLY_PROTECTED")
            if (location, backup_key) in minimum_protected:
                reasons.append("MINIMUM_COMPLETE_SET")
            if key in latest:
                reasons.append("LATEST_COMPONENT")
            if blockers:
                reasons.extend(blockers)
            classification = ("blocked" if reasons else "candidate") if expired else ("retained" if days else "blocked")
            counts["components"] += 1
            counts["expired"] += int(expired)
            counts[classification] += 1
            counts["monthly_protected"] += int("MONTHLY_PROTECTED" in reasons)
            counts["minimum_protected"] += int("MINIMUM_COMPLETE_SET" in reasons)
            details.append({"backup_key": backup_key, "object_key": row["object_key"], "location": location,
                            "kind": kind, "anchor": row["anchor"].isoformat(), "expired": expired,
                            "classification": classification, "reasons": sorted(set(reasons or ["RETENTION_WINDOW"] if not expired else reasons or ["EXPIRED_SIMULATED_CANDIDATE"])),
                            "executable": False, "operational_evidence_verified": False})
        budget.check()
        require(catalog_digest(catalog_from(adapter.snapshot(budget), instant, policy)) == snapshot_digest, "INVENTORY_CHANGED")
        budget.check()
        result.update(counts=counts, details=details[:MAX_DETAILS], details_truncated=len(details) > MAX_DETAILS,
                      next_state={"format": "f19-monthly-state-v1", "policy_digest": seal(policy),
                                  "observed_at": instant.isoformat(), "selections": selections,
                                  "observations": observations})
        result["next_state"]["state_id"] = seal(result["next_state"])
        result["status"] = "blocked" if blockers else "simulated_plan"
        result["exit_code"] = 2 if blockers else 0
        result["plan_id"] = seal({k: v for k, v in result.items() if k != "plan_id"})
        bounded(result, MAX_OUTPUT)
        return result
    except (Exception, KeyboardInterrupt) as error:
        code = str(error) if isinstance(error, RetentionError) and str(error) in CODES else (
            "CANCELLED" if isinstance(error, KeyboardInterrupt) else "INPUT_INVALID")
        result.update(status="unknown", exit_code=2, blockers=[code], details=[], counts={},
                      next_state=None, plan_id=None, monthly={}, inventory_complete=False,
                      requires_revalidation=True)
        return result


def revalidate_proposal(value, *, now, inventory_fingerprint, policy=None, previous=None):
    """Bounded structural/freshness check, not authentication or deletion authority."""
    bounded(value, MAX_OUTPUT)
    require(isinstance(value, dict) and set(value) == set(template()), "PLAN_INVALID")
    require(value["format"] == "f19-retention-plan-v1" and value["scope"] == "synthetic_only"
            and value["status"] == "simulated_plan" and type(value["exit_code"]) is int
            and value["exit_code"] == 0, "PLAN_INVALID")
    false_flags = ("executable", "deletion_performed", "remote_upload_confirmed", "remote_integrity_verified",
                   "external_verified", "restore_verified", "cryptographic_verification",
                   "state_persistence_verified", "details_truncated")
    require(all(value[k] is False for k in false_flags)
            and value["requires_revalidation"] is True and value["inventory_complete"] is True
            and value["blockers"] == [] and value["policy_confirmed"] is True
            and value["operational_blockers"] == template()["operational_blockers"], "PLAN_INVALID")
    require(value["plan_id"] == seal({k: v for k, v in value.items() if k != "plan_id"}), "PLAN_INVALID")
    current_policy = policy_from(policy)
    require(value["policy"] == current_policy
            and value["context_fingerprint"] == seal({"policy": current_policy, "previous": previous}),
            "PLAN_INVALID")
    instant, observed = timestamp(now), timestamp(value["observed_at"])
    require(observed <= instant <= timestamp(value["valid_until"]), "PLAN_EXPIRED")
    require(timestamp(value["valid_until"]) - observed == dt.timedelta(seconds=current_policy["ttl_seconds"]),
            "PLAN_INVALID")
    require(isinstance(inventory_fingerprint, str) and HEX.fullmatch(inventory_fingerprint)
            and inventory_fingerprint == value["inventory_fingerprint"], "INVENTORY_CHANGED")
    require(isinstance(value["details"], list) and len(value["details"]) <= MAX_DETAILS, "PLAN_INVALID")
    counts = dict.fromkeys(("components", "retained", "expired", "monthly_protected",
                            "minimum_protected", "candidate", "blocked"), 0)
    seen = set()
    for row in value["details"]:
        require(isinstance(row, dict) and set(row) ==
                {"backup_key", "object_key", "location", "kind", "anchor", "expired", "classification",
                 "reasons", "executable", "operational_evidence_verified"}, "PLAN_INVALID")
        require(all(isinstance(row[k], str) and HEX.fullmatch(row[k]) for k in ("backup_key", "object_key"))
                and row["location"] in ("local", "external") and row["kind"] in e.KINDS
                and type(row["expired"]) is bool and row["classification"] in ("retained", "blocked", "candidate")
                and row["executable"] is False and row["operational_evidence_verified"] is False
                and isinstance(row["reasons"], list) and row["reasons"]
                and all(isinstance(reason, str) and re.fullmatch(r"[A-Z_]{3,80}", reason) for reason in row["reasons"]),
                "PLAN_INVALID")
        key = (row["location"], row["backup_key"], row["kind"])
        require(key not in seen and timestamp(row["anchor"]) <= observed, "PLAN_INVALID")
        seen.add(key)
        if row["classification"] == "candidate":
            require(row["expired"] and row["reasons"] == ["EXPIRED_SIMULATED_CANDIDATE"], "PLAN_INVALID")
        if row["classification"] == "retained":
            require(not row["expired"], "PLAN_INVALID")
        counts["components"] += 1
        counts[row["classification"]] += 1
        counts["expired"] += int(row["expired"])
        counts["monthly_protected"] += int("MONTHLY_PROTECTED" in row["reasons"])
        counts["minimum_protected"] += int("MINIMUM_COMPLETE_SET" in row["reasons"])
    require(isinstance(value["counts"], dict) and set(value["counts"]) == set(counts)
            and all(type(v) is int and v >= 0 for v in value["counts"].values())
            and value["counts"] == counts, "PLAN_INVALID")
    prior_from(value["next_state"], current_policy, observed)
    require(value["next_state"]["observed_at"] == value["observed_at"]
            and isinstance(value["monthly"], dict)
            and set(value["monthly"]) == {"selections", "missing_months", "late_candidate_conflicts", "persistence_verified"}
            and value["monthly"]["selections"] == value["next_state"]["selections"]
            and value["monthly"]["persistence_verified"] is False
            and value["state_status"] in ("missing_initial", "loaded"), "PLAN_INVALID")
    return {"fresh": True, "executable": False, "operational_evidence_verified": False}


def render(result):
    raw = encoded(result)
    require(len(raw) <= MAX_OUTPUT, "LIMIT_EXCEEDED")
    return raw.decode("utf-8")


class SafeParser(argparse.ArgumentParser):
    def error(self, message):
        raise RetentionError("INPUT_INVALID")


def main(argv=None):
    parser = SafeParser(description=__doc__)
    parser.add_argument("--policy", required=True)
    parser.add_argument("--catalog")
    parser.add_argument("--previous")
    parser.add_argument("--now")
    parser.add_argument("--simulate", action="store_true")
    try:
        args = parser.parse_args(argv)
        policy = read_input(args.policy)
        # Default invocation never reads a catalog/state or inspects storage.
        if not args.simulate:
            result = plan(policy)
        else:
            require(args.catalog is not None and args.now is not None, "INPUT_INVALID")
            result = plan(policy, adapter=SyntheticInventory(read_input(args.catalog)),
                          previous=read_input(args.previous) if args.previous else None,
                          now=args.now, simulate=True)
        print(render(result))
        return result["exit_code"]
    except (Exception, KeyboardInterrupt):
        result = template()
        result.update(status="unknown", blockers=["INPUT_INVALID"])
        print(render(result))
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

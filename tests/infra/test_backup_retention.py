"""F19-3C synthetic catalogs only; no operational storage, encryption or deletion."""
import ast
import contextlib
import copy
import datetime as dt
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("f19_retention", ROOT / "ops/backup_retention.py")
r = importlib.util.module_from_spec(spec)
spec.loader.exec_module(r)
NOW = "2026-11-25T00:00:00+00:00"


def policy(**updates):
    result = {"format": "f19-retention-policy-v1", "external_db_days": 14,
              "external_pdf_days": 7, "monthly_months": 6, "local_days": 7,
              "min_complete_sets": 2, "monthly_rule": "first_qualified_kst",
              "monthly_window": "current_and_previous_five", "monthly_full_set": True,
              "first_day_fallback": True, "time_basis": "latest_completion", "ttl_seconds": 300}
    result.update(updates)
    return result


def identity(day):
    parsed = dt.datetime.fromisoformat(day)
    return parsed.strftime("%Y%m%dT%H%M%SZ_") + hashlib.sha256(day.encode()).hexdigest()[:32]


def backup_key(day):
    return hashlib.sha256(json.dumps(identity(day), separators=(",", ":")).encode()).hexdigest()


def item(day, location="external", kinds=None, checks=None):
    bid = identity(day)
    records = [{"path": "database.dump", "size": 23, "sha256": "1"*64},
               {"path": "database-metadata.json", "size": 4, "sha256": "2"*64},
               {"path": "documents/"+"a"*32+".pdf", "size": 8, "sha256": "3"*64}]
    execution = r.b.execution_state(bid)
    execution.update(phase="complete", db_dump_success=True, pdf_copy_success=True,
                     api_shutdown_verified=True, consistency_verified=True, api_restart_success=True,
                     api_healthcheck_success=True, local_integrity_verified=True,
                     api_initial_state="running", stop_intent=True, stop_owned=True,
                     api_exit_code=143, api_oom_killed=False, api_forced=False,
                     api_stop_reason="requested_sigterm", http_drained=True, background_drained=True,
                     other_writers_fenced=True, shutdown_policy_verified=True, api_id="a"*64,
                     shutdown_evidence_id="b"*64, api_downtime_seconds=1, total_seconds=2)
    manifest = {"format": "f19-bundle-v1", "backup_id": bid, "created_at_utc": day,
                "source": {"commit": "a"*40, "deployment_version_verified": False},
                "tool": {"commit": "b"*40, "files": {"ops/backup.py": "c"*64, "ops/postgres.py": "d"*64}},
                "database": records[0], "database_metadata": records[1], "documents": [records[2]],
                "consistency": {"method": "api-graceful-stop", "verified": True},
                "excluded": ["seed_classpath_pdfs_require_application_image", "nlp_data_and_models",
                             "secrets_and_tls", "postgres_global_roles_and_grants"],
                "status": {"incomplete": False, "local_complete": True, "consistency_verified": True,
                           "external_verified": False, "restore_verified": False},
                "policy": dict(r.b.POLICY), "execution": execution, "license_review_complete": False}
    raw = json.dumps(manifest, sort_keys=True)
    seal = hashlib.sha256(raw.encode()).hexdigest()
    kinds = ["db", "pdf"] if kinds is None else kinds
    flags = {"local_complete": True, "package_created": True, "encryption_complete": True,
             "external_copy_complete": True, "external_copy_verified": True,
             "remote_upload_confirmed": False, "remote_integrity_verified": False,
             "external_verified": False, "restore_verified": False}
    receipts = [{"format": "f19-external-v1", "backup_id": bid, "run_id": "d"*32, "kind": kind,
                 "source_manifest_sha256": seal, "ciphertext": {"filename": bid+"-"+kind+".age",
                 "size": 100, "sha256": "5"*64}, "mode": "synthetic", "crypto": "mock",
                 "status": dict(flags)} for kind in kinds]
    return {"location": location, "kinds": kinds,
            "object_id": hashlib.sha256((bid+location+"".join(kinds)).encode()).hexdigest(),
            "manifest_json": raw, "publication": {"format": "f19-publication-v1", "backup_id": bid,
            "manifest_sha256": seal}, "verification": {"backup_id": bid, "integrity_verified": True,
            "consistency_evidence_recorded": True, "external_verified": False, "restore_verified": False,
            "manifest_sha256": seal}, "files": copy.deepcopy(records), "receipts": receipts,
            "ciphertexts": [{"kind": k, "size": 100, "sha256": "5"*64} for k in kinds],
            "completed_at": day, "published_at": day, "external_completed_at": day,
            "checks": {k: True for k in ("encryption", "remote_upload", "remote_integrity", "restore", "consistency")}
                      if checks is None else checks, "operator_hold": False}


def catalog(items=None, now=NOW):
    if items is None:
        items = [item(f"2026-11-{day:02d}T00:00:00+00:00", location)
                 for day in range(1, 5) for location in ("local", "external")]
    return {"format": "f19-retention-catalog-v1", "mode": "synthetic", "observed_at": now,
            "generation": "a"*64, "owner_token": "b"*64, "lock_owned": True, "complete": True,
            "pages_complete": True, "busy": False, "disk_risk": False, "items": items}


def run(cat=None, pol=None, **kwargs):
    return r.plan(policy() if pol is None else pol, adapter=r.SyntheticInventory(catalog() if cat is None else cat),
                  now=kwargs.pop("now", NOW), simulate=True, **kwargs)


def details(result, day, kind="db", location="external"):
    return next(d for d in result["details"] if d["backup_key"] == backup_key(day)
                and d["kind"] == kind and d["location"] == location)


class DailyTests(unittest.TestCase):
    def test_default_has_no_adapter_access(self):
        adapter = r.InventoryAdapter()
        with patch.object(adapter, "snapshot", side_effect=AssertionError("must not inspect")):
            result = r.plan(policy(), adapter=adapter)
        self.assertEqual("not_checked", result["status"])

    def test_simulated_plan_is_never_executable(self):
        result = run()
        self.assertEqual("simulated_plan", result["status"])
        self.assertGreater(result["counts"]["candidate"], 0)
        self.assertFalse(result["executable"])
        self.assertTrue(all(not d["executable"] for d in result["details"]))

    def test_db_fourteen_day_boundary(self):
        for offset, expired in ((-1, False), (0, False), (1, True)):
            with self.subTest(offset=offset):
                when = (dt.datetime.fromisoformat(NOW)-dt.timedelta(days=14, seconds=offset)).isoformat()
                cat = catalog()
                cat["items"].append(item(when))
                self.assertEqual(expired, details(run(cat), when)["expired"])

    def test_pdf_seven_day_boundary(self):
        for offset, expired in ((-1, False), (0, False), (1, True)):
            with self.subTest(offset=offset):
                when = (dt.datetime.fromisoformat(NOW)-dt.timedelta(days=7, seconds=offset)).isoformat()
                cat = catalog()
                cat["items"].append(item(when))
                self.assertEqual(expired, details(run(cat), when, "pdf")["expired"])

    def test_local_seven_day_boundary(self):
        for offset, expired in ((0, False), (1, True)):
            when = (dt.datetime.fromisoformat(NOW)-dt.timedelta(days=7, seconds=offset)).isoformat()
            cat = catalog()
            cat["items"].append(item(when, "local"))
            self.assertEqual(expired, details(run(cat), when, location="local")["expired"])

    def test_db_pdf_different_windows(self):
        when = "2026-11-15T00:00:00+00:00"
        cat = catalog()
        cat["items"].append(item(when))
        result = run(cat)
        self.assertFalse(details(result, when)["expired"])
        self.assertTrue(details(result, when, "pdf")["expired"])

    def test_completion_not_creation_controls_retention(self):
        cat = catalog()
        for row in cat["items"][2:4]:
            row["completed_at"] = row["published_at"] = row["external_completed_at"] = "2026-11-24T00:00:00+00:00"
        self.assertFalse(details(run(cat), "2026-11-02T00:00:00+00:00", location="local")["expired"])

    def test_external_delay_preserves_full_window(self):
        cat = catalog()
        cat["items"][2]["external_completed_at"] = "2026-11-24T00:00:00+00:00"
        self.assertFalse(details(run(cat), "2026-11-02T00:00:00+00:00", location="local")["expired"])

    def test_local_policy_unconfirmed_blocks_local(self):
        result = run(pol=policy(local_days=None))
        rows = [d for d in result["details"] if d["location"] == "local"]
        self.assertTrue(all(d["classification"] == "blocked" for d in rows))

    def test_policy_unconfirmed_blocks_candidates(self):
        for key in ("min_complete_sets", "monthly_rule", "monthly_window", "monthly_full_set",
                    "first_day_fallback", "time_basis"):
            with self.subTest(key=key):
                result = run(pol=policy(**{key: None}))
                self.assertIn("POLICY_UNCONFIRMED", result["blockers"])
                self.assertEqual(0, result["counts"]["candidate"])

    def test_bad_policy_inputs(self):
        for key, value in (("external_db_days", True), ("external_pdf_days", 14),
                           ("monthly_months", 180), ("min_complete_sets", 1),
                           ("local_days", 0), ("ttl_seconds", float("nan")),
                           ("monthly_full_set", False), ("first_day_fallback", 1),
                           ("ttl_seconds", 10**100)):
            with self.subTest(key=key), self.assertRaises(r.RetentionError):
                r.policy_from(policy(**{key: value}))

    def test_timezone_required_and_future_rejected(self):
        for date in ("2026-11-01T00:00:00", "2027-01-01T00:00:00+00:00", "invalid"):
            cat = catalog()
            cat["items"][0]["completed_at"] = date
            self.assertEqual("unknown", run(cat)["status"])

    def test_bad_completion_order(self):
        cat = catalog()
        cat["items"][0]["completed_at"] = "2026-10-01T00:00:00+00:00"
        self.assertIn("TIME_INVALID", run(cat)["blockers"])


class MonthlyTests(unittest.TestCase):
    def test_first_backup_not_last_selected(self):
        selected = run()["monthly"]["selections"]["2026-11"]
        self.assertEqual(backup_key("2026-11-01T00:00:00+00:00"), selected["backup_key"])

    def test_first_day_failure_uses_first_qualified(self):
        cat = catalog()
        cat["items"][1]["checks"]["encryption"] = False
        result = run(cat)
        self.assertEqual(backup_key("2026-11-02T00:00:00+00:00"),
                         result["monthly"]["selections"]["2026-11"]["backup_key"])

    def test_fallback_can_be_explicitly_disabled(self):
        cat = catalog()
        cat["items"] = [row for row in cat["items"] if "2026-11-01" not in row["manifest_json"]]
        self.assertIn("CURRENT_MONTHLY_MISSING", run(cat, policy(first_day_fallback=False))["blockers"])

    def test_restart_preserves_selection(self):
        first = run()
        result = run(previous=json.loads(json.dumps(first["next_state"])))
        self.assertEqual(first["monthly"]["selections"], result["monthly"]["selections"])
        self.assertEqual("loaded", result["state_status"])
        self.assertFalse(result["state_persistence_verified"])

    def test_late_earlier_candidate_does_not_replace(self):
        cat = catalog()
        cat["items"][1]["checks"]["encryption"] = False
        first = run(cat)
        second = run(previous=first["next_state"])
        self.assertEqual(first["monthly"]["selections"], second["monthly"]["selections"])
        self.assertEqual(["2026-11"], second["monthly"]["late_candidate_conflicts"])

    def test_missing_current_month_blocks_expiry(self):
        cat = catalog([item("2026-10-01T00:00:00+00:00"), item("2026-10-02T00:00:00+00:00")])
        result = run(cat)
        self.assertIn("CURRENT_MONTHLY_MISSING", result["blockers"])
        self.assertEqual(0, result["counts"]["candidate"])

    def test_changed_selected_manifest_refused(self):
        first = run()
        first["next_state"]["selections"]["2026-11"]["manifest_sha256"] = "0"*64
        first["next_state"]["state_id"] = r.seal({k:v for k,v in first["next_state"].items() if k!="state_id"})
        self.assertIn("MONTHLY_STATE_CONFLICT", run(previous=first["next_state"])["blockers"])

    def test_selected_backup_missing_refused(self):
        first = run()
        cat = catalog()
        cat["items"] = cat["items"][2:]
        self.assertIn("MONTHLY_STATE_CONFLICT", run(cat, previous=first["next_state"])["blockers"])

    def test_kst_month_boundary(self):
        when = "2026-10-31T15:00:00+00:00"
        cat = catalog()
        cat["items"].append(item(when))
        self.assertEqual(backup_key(when), run(cat)["monthly"]["selections"]["2026-11"]["backup_key"])

    def test_six_calendar_months_not_180_days(self):
        cat = catalog()
        for month in (5, 6, 7, 8, 9, 10):
            cat["items"].append(item(f"2026-{month:02d}-01T00:00:00+00:00"))
        result = run(cat)
        self.assertNotIn("MONTHLY_PROTECTED", details(result, "2026-05-01T00:00:00+00:00")["reasons"])
        self.assertIn("MONTHLY_PROTECTED", details(result, "2026-06-01T00:00:00+00:00")["reasons"])

    def test_year_change_window(self):
        result = run(catalog([], now="2027-01-02T00:00:00+00:00"), now="2027-01-02T00:00:00+00:00")
        self.assertEqual(["2027-01","2026-12","2026-11","2026-10","2026-09","2026-08"],
                         result["monthly"]["missing_months"])

    def test_leap_day_and_february(self):
        self.assertEqual(29, r.timestamp("2024-02-29T12:00:00+00:00").day)
        with self.assertRaises(r.RetentionError):
            r.timestamp("2026-02-29T12:00:00+00:00")
        result = run(catalog([], now="2024-03-01T00:00:00+00:00"), now="2024-03-01T00:00:00+00:00")
        self.assertEqual("2024-02", result["monthly"]["missing_months"][1])

    def test_monthly_and_daily_overlap_is_one_object(self):
        result = run()
        self.assertEqual(16, result["counts"]["components"])
        self.assertEqual(4, result["counts"]["monthly_protected"])

    def test_monthly_db_pdf_must_share_backup_id(self):
        cat = catalog([item("2026-11-01T00:00:00+00:00", kinds=["db"]),
                       item("2026-11-02T00:00:00+00:00", kinds=["pdf"])])
        self.assertIn("CURRENT_MONTHLY_MISSING", run(cat)["blockers"])

    def test_single_component_rows_combine_normally(self):
        cat = catalog()
        original = cat["items"].pop(1)
        for kind in ("db", "pdf"):
            row = copy.deepcopy(original)
            row["kinds"] = [kind]
            row["object_id"] = hashlib.sha256(kind.encode()).hexdigest()
            row["receipts"] = [v for v in row["receipts"] if v["kind"] == kind]
            row["ciphertexts"] = [v for v in row["ciphertexts"] if v["kind"] == kind]
            cat["items"].append(row)
        self.assertEqual("simulated_plan", run(cat)["status"])


class ProtectionTests(unittest.TestCase):
    def test_latest_db_and_pdf_individually_protected(self):
        result = run()
        for kind in ("db", "pdf"):
            self.assertIn("LATEST_COMPONENT", details(result, "2026-11-04T00:00:00+00:00", kind)["reasons"])

    def test_two_complete_sets_protected_simultaneously(self):
        result = run()
        for day in (3,4):
            for location in ("local","external"):
                for kind in ("db","pdf"):
                    self.assertIn("MINIMUM_COMPLETE_SET",
                                  details(result, f"2026-11-{day:02d}T00:00:00+00:00", kind, location)["reasons"])
        remaining = {(d["location"], d["backup_key"]) for d in result["details"]
                     if d["classification"] != "candidate"}
        self.assertGreaterEqual(len(remaining), 4)

    def test_insufficient_complete_sets_blocks_all(self):
        result = run(catalog([item("2026-11-01T00:00:00+00:00")]))
        self.assertIn("MINIMUM_COMPLETE_SETS_UNCONFIRMED", result["blockers"])

    def test_operator_hold(self):
        cat = catalog()
        cat["items"][3]["operator_hold"] = True
        self.assertIn("OPERATOR_HOLD", details(run(cat), "2026-11-02T00:00:00+00:00")["reasons"])

    def test_remote_upload_unconfirmed_preserves_local(self):
        cat = catalog()
        cat["items"][2]["checks"]["remote_upload"] = False
        row = details(run(cat), "2026-11-02T00:00:00+00:00", location="local")
        self.assertEqual("blocked", row["classification"])
        self.assertIn("EXTERNAL_OR_RESTORE_UNVERIFIED", row["reasons"])

    def test_all_missing_checks_preserve_local(self):
        for check in ("remote_integrity","restore","consistency","encryption"):
            cat = catalog()
            cat["items"][2]["checks"][check] = False
            self.assertEqual("blocked", details(run(cat), "2026-11-02T00:00:00+00:00", location="local")["classification"])

    def test_missing_receipt_is_unverified_not_success(self):
        cat = catalog()
        cat["items"][2]["receipts"] = []
        self.assertEqual("blocked", details(run(cat), "2026-11-02T00:00:00+00:00", location="local")["classification"])

    def test_disk_risk_never_overrides_protection(self):
        cat = catalog()
        cat["disk_risk"] = True
        result = run(cat)
        self.assertEqual(run()["counts"], result["counts"])
        self.assertTrue(all(not d["executable"] for d in result["details"]))

    def test_no_operational_flags_promoted(self):
        result = run()
        for key in ("remote_upload_confirmed","remote_integrity_verified","external_verified",
                    "restore_verified","cryptographic_verification","deletion_performed","executable"):
            self.assertIs(False, result[key])

    def test_incomplete_catalog_and_pages_block_candidates(self):
        for key in ("complete","pages_complete"):
            cat = catalog()
            cat[key] = False
            result = run(cat)
            self.assertIn("CATALOG_INCOMPLETE", result["blockers"])
            self.assertEqual(0, result["counts"]["candidate"])

    def test_busy_and_unknown_lock_block_candidates(self):
        for key, value, expected in (("busy",True,"BUSY"),("lock_owned",False,"LOCK_UNVERIFIED")):
            cat = catalog()
            cat[key] = value
            self.assertIn(expected, run(cat)["blockers"])


class EvidenceTests(unittest.TestCase):
    def test_duplicate_backup_component(self):
        cat = catalog()
        extra = copy.deepcopy(cat["items"][0])
        extra["object_id"] = "f"*64
        cat["items"].append(extra)
        self.assertIn("DUPLICATE_COMPONENT", run(cat)["blockers"])

    def test_duplicate_object(self):
        cat = catalog()
        cat["items"].append(copy.deepcopy(cat["items"][0]))
        self.assertIn("DUPLICATE_COMPONENT", run(cat)["blockers"])

    def test_manifest_size_and_sha_mismatch(self):
        cat = catalog()
        cat["items"][0]["files"][0]["size"] += 1
        self.assertIn("FILE_MISMATCH", run(cat)["blockers"])
        cat = catalog()
        cat["items"][0]["files"][0]["sha256"] = "0"*64
        self.assertIn("FILE_MISMATCH", run(cat)["blockers"])

    def test_manifest_paths_rejected(self):
        for path in ("../database.dump","/private/path","documents/../x.pdf","documents/x.pdf","C:/secret"):
            cat = catalog()
            cat["items"][0]["files"][0]["path"] = path
            self.assertEqual("unknown", run(cat)["status"])

    def test_publication_mismatch(self):
        cat = catalog()
        cat["items"][0]["publication"]["manifest_sha256"] = "0"*64
        self.assertIn("PUBLICATION_INVALID", run(cat)["blockers"])

    def test_corrupt_manifest(self):
        for raw in ("{}", "not-json", '{"format":"f19-bundle-v1","format":"other"}'):
            cat = catalog()
            cat["items"][0]["manifest_json"] = raw
            self.assertEqual("unknown", run(cat)["status"])

    def test_missing_fields_and_versions(self):
        cat = catalog()
        del cat["items"][0]["files"]
        self.assertEqual("unknown", run(cat)["status"])
        cat = catalog()
        cat["format"] = "other"
        self.assertIn("CATALOG_INVALID", run(cat)["blockers"])

    def test_ciphertext_mismatch(self):
        cat = catalog()
        cat["items"][0]["ciphertexts"][0]["sha256"] = "f"*64
        self.assertIn("RECEIPT_INVALID", run(cat)["blockers"])

    def test_receipt_remote_flags_cannot_be_forged(self):
        for flag in ("remote_upload_confirmed","remote_integrity_verified","external_verified","restore_verified"):
            cat = catalog()
            cat["items"][0]["receipts"][0]["status"][flag] = True
            self.assertIn("RECEIPT_INVALID", run(cat)["blockers"])

    def test_operational_mode_claim_refused(self):
        cat = catalog()
        cat["mode"] = "operational"
        self.assertIn("SIMULATION_ONLY", run(cat)["blockers"])

    def test_receipt_modes_and_ids_refused(self):
        for key, value in (("mode","operational"),("crypto","age"),("kind","../db"),("backup_id","../private")):
            cat = catalog()
            cat["items"][0]["receipts"][0][key] = value
            self.assertEqual("unknown", run(cat)["status"])

    def test_duplicate_file_paths(self):
        cat = catalog()
        cat["items"][0]["files"][1] = cat["items"][0]["files"][0]
        self.assertIn("FILE_MISMATCH", run(cat)["blockers"])

    def test_bad_integer_values(self):
        for value in (True, -1, 10**100, float("nan"), float("inf")):
            cat = catalog()
            cat["items"][0]["files"][0]["size"] = value
            self.assertEqual("unknown", run(cat)["status"])

    def test_raw_object_id_not_in_output(self):
        cat = catalog()
        output = r.render(run(cat))
        self.assertNotIn(cat["items"][0]["object_id"], output)
        self.assertNotIn(identity("2026-11-01T00:00:00+00:00"), output)
        self.assertNotIn("database.dump", output)


class BoundaryTests(unittest.TestCase):
    def test_state_corruption_and_version(self):
        for old in ({}, {"format":"bad"}, []):
            self.assertEqual("unknown", run(previous=old)["status"])

    def test_state_policy_change_is_not_silent_reset(self):
        old = run()["next_state"]
        self.assertIn("STATE_CHANGED_POLICY", run(previous=old, pol=policy(local_days=None))["blockers"])

    def test_time_reversed(self):
        old = run()["next_state"]
        old["observed_at"] = "2026-11-26T00:00:00+00:00"
        self.assertIn("TIME_REVERSED", run(previous=old)["blockers"])

    def test_stale_catalog(self):
        cat = catalog(now="2026-11-24T00:00:00+00:00")
        self.assertIn("TIME_INVALID", run(cat)["blockers"])

    def test_inventory_change_invalidates_plan(self):
        class Changed(r.SyntheticInventory):
            def snapshot(self, budget):
                result = super().snapshot(budget)
                self.value["generation"] = "d"*64
                return result
        result = r.plan(policy(), adapter=Changed(catalog()), now=NOW, simulate=True)
        self.assertIn("INVENTORY_CHANGED", result["blockers"])
        self.assertEqual([], result["details"])
        self.assertIsNone(result["next_state"])

    def test_lock_owner_change_invalidates_plan(self):
        class Changed(r.SyntheticInventory):
            def snapshot(self, budget):
                result = super().snapshot(budget)
                self.value["owner_token"] = "d"*64
                return result
        self.assertIn("INVENTORY_CHANGED", r.plan(policy(),adapter=Changed(catalog()),now=NOW,simulate=True)["blockers"])

    def test_adapter_error_sanitized(self):
        class Broken(r.InventoryAdapter):
            mode = "synthetic"
            def snapshot(self, budget):
                raise PermissionError("token-secret /private/path")
        result = r.plan(policy(), adapter=Broken(), now=NOW, simulate=True)
        self.assertNotIn("private", r.render(result))
        self.assertEqual("unknown", result["status"])

    def test_timeout(self):
        clock = iter([0,11]).__next__
        self.assertIn("DEADLINE", run(clock=clock)["blockers"])

    def test_cancellation(self):
        self.assertIn("CANCELLED", run(cancelled=lambda: True)["blockers"])

    def test_keyboard_interrupt(self):
        class Interrupted(r.InventoryAdapter):
            mode = "synthetic"
            def snapshot(self, budget):
                raise KeyboardInterrupt()
        result = r.plan(policy(),adapter=Interrupted(),now=NOW,simulate=True)
        self.assertIn("CANCELLED", result["blockers"])

    def test_max_inventory(self):
        cat = catalog()
        cat["items"] = [cat["items"][0]]*257
        self.assertIn("LIMIT_EXCEEDED", run(cat)["blockers"])

    def test_json_limits(self):
        for raw in (b'{"x":1,"x":2}', b'{"x":NaN}', b'{"x":Infinity}', b'\xff', b'['*49+b']'*49):
            with self.subTest(raw=raw[:20]), self.assertRaises(r.RetentionError):
                r.json_value(raw)
        with self.assertRaises(r.RetentionError):
            r.json_value(b"x"*(r.MAX_INPUT+1))

    def test_render_limit(self):
        with self.assertRaises(r.RetentionError):
            r.render({"x":"a"*(r.MAX_OUTPUT+1)})

    def test_cli_default_does_not_read_catalog(self):
        with patch.object(r,"read_input",return_value=policy()) as read, contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(2,r.main(["--policy","/explicit/policy.json","--catalog","/must-not-read/catalog.json"]))
        self.assertEqual(1,read.call_count)

    def test_bad_cli_args_do_not_echo(self):
        with contextlib.redirect_stdout(io.StringIO()) as output, contextlib.redirect_stderr(io.StringIO()) as error:
            self.assertEqual(2,r.main(["--secret-private-path"]))
        self.assertNotIn("secret",output.getvalue()+error.getvalue())

    def test_read_explicit_temp_input(self):
        with tempfile.TemporaryDirectory() as folder:
            path=Path(folder)/"catalog.json"
            path.write_text(json.dumps(catalog()),encoding="utf-8")
            self.assertEqual(catalog(),r.read_input(str(path)))

    def test_symlink_input_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            source=Path(folder)/"source.json"
            source.write_text("{}",encoding="utf-8")
            link=Path(folder)/"link.json"
            try:
                link.symlink_to(source)
            except OSError:
                with self.assertRaises(r.RetentionError):
                    r.read_input("../relative.json")
                return
            with self.assertRaises(r.RetentionError):
                r.read_input(str(link))

    def test_hardlink_input_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            source=Path(folder)/"source.json"
            source.write_text("{}",encoding="utf-8")
            link=Path(folder)/"link.json"
            os.link(source,link)
            with self.assertRaises(r.RetentionError):
                r.read_input(str(link))

    def test_no_delete_write_network_or_process_api(self):
        tree=ast.parse((ROOT/"ops/backup_retention.py").read_text(encoding="utf-8"))
        forbidden={"unlink","remove","rmdir","rmtree","rename","replace","mkdir","write_text",
                   "write_bytes","Popen","run","system","urlopen","connect","scandir","iterdir","rglob"}
        for node in ast.walk(tree):
            if isinstance(node,ast.Call) and isinstance(node.func,ast.Attribute):
                self.assertNotIn(node.func.attr,forbidden)


class AdditionalSafetyTests(unittest.TestCase):
    def test_fresh_proposal_still_cannot_execute(self):
        result = run()
        checked = r.revalidate_proposal(result,now=NOW,policy=policy(),inventory_fingerprint=result["inventory_fingerprint"])
        self.assertEqual({"fresh":True,"executable":False,"operational_evidence_verified":False},checked)

    def test_expired_proposal_refused(self):
        result=run()
        with self.assertRaisesRegex(r.RetentionError,"PLAN_EXPIRED"):
            r.revalidate_proposal(result,now="2026-11-25T00:05:01+00:00",policy=policy(),inventory_fingerprint=result["inventory_fingerprint"])

    def test_plan_exact_ttl_boundary(self):
        result=run()
        self.assertFalse(r.revalidate_proposal(result,now="2026-11-25T00:05:00+00:00",
                                              policy=policy(),inventory_fingerprint=result["inventory_fingerprint"])["executable"])

    def test_tampered_proposal_refused(self):
        result=run()
        result["counts"]["candidate"]+=1
        with self.assertRaisesRegex(r.RetentionError,"PLAN_INVALID"):
            r.revalidate_proposal(result,now=NOW,policy=policy(),inventory_fingerprint=result["inventory_fingerprint"])

    def test_new_inventory_refuses_old_proposal(self):
        with self.assertRaisesRegex(r.RetentionError,"INVENTORY_CHANGED"):
            r.revalidate_proposal(run(),now=NOW,policy=policy(),inventory_fingerprint="0"*64)

    def test_local_receipt_without_remote_object_still_protected(self):
        cat=catalog()
        cat["items"].pop(3)
        row=details(run(cat),"2026-11-02T00:00:00+00:00",location="local")
        self.assertIn("EXTERNAL_OR_RESTORE_UNVERIFIED",row["reasons"])

    def test_remote_verification_failure_protects_local_even_if_local_claims_success(self):
        cat=catalog()
        cat["items"][3]["checks"]["remote_integrity"]=False
        row=details(run(cat),"2026-11-02T00:00:00+00:00",location="local")
        self.assertEqual("blocked",row["classification"])

    def test_source_manifest_conflicts_across_locations_refused(self):
        cat=catalog()
        row=cat["items"][0]
        manifest=json.loads(row["manifest_json"])
        manifest["source"]["commit"]="c"*40
        row["manifest_json"]=json.dumps(manifest)
        digest=hashlib.sha256(row["manifest_json"].encode()).hexdigest()
        row["publication"]["manifest_sha256"]=digest
        row["verification"]["manifest_sha256"]=digest
        for receipt in row["receipts"]:
            receipt["source_manifest_sha256"]=digest
        self.assertIn("MANIFEST_INVALID",run(cat)["blockers"])

    def test_incomplete_execution_refused(self):
        cat=catalog()
        row=cat["items"][0]
        manifest=json.loads(row["manifest_json"])
        manifest["execution"]["phase"]="failed"
        row["manifest_json"]=json.dumps(manifest)
        digest=hashlib.sha256(row["manifest_json"].encode()).hexdigest()
        row["publication"]["manifest_sha256"]=digest
        row["verification"]["manifest_sha256"]=digest
        self.assertIn("MANIFEST_INVALID",run(cat)["blockers"])

    def test_invalid_fsid_object_identifier_cannot_be_path(self):
        cat=catalog()
        cat["items"][0]["object_id"]="../private/path"
        result=run(cat)
        self.assertEqual("unknown",result["status"])
        self.assertNotIn("private",r.render(result))

    def test_deterministic_plan_checksum(self):
        self.assertEqual(run()["plan_id"],run()["plan_id"])

    def test_details_limit_blocks_candidates(self):
        items=[]
        for day in range(1,32):
            when=f"2026-10-{day:02d}T00:00:00+00:00"
            for location in ("local","external"):
                items.append(item(when,location))
        items.extend(catalog()["items"])
        result=run(catalog(items))
        self.assertEqual("blocked",result["status"])
        self.assertTrue(result["details_truncated"])
        self.assertEqual(0,result["counts"]["candidate"])

    def test_existing_f19_bundle_projection_accepted_without_promotion(self):
        import test_backup as fixtures
        fixture=fixtures.BackupTests()
        fixture.setUp()
        try:
            bundle=fixture.make_bundle()
            verified=fixtures.b.verify(bundle)
            manifest=fixtures.b.read_json(bundle/"manifest.json")
            when=manifest["created_at_utc"]
            row=item(when)
            row["manifest_json"]=(bundle/"manifest.json").read_text(encoding="utf-8")
            row["publication"]=fixtures.b.read_json(bundle/"publication.json")
            row["verification"]=verified
            row["files"]=[manifest["database"],manifest["database_metadata"],*manifest["documents"]]
            row["completed_at"]=row["published_at"]=row["external_completed_at"]=when
            for receipt in row["receipts"]:
                receipt["backup_id"]=manifest["backup_id"]
                receipt["source_manifest_sha256"]=verified["manifest_sha256"]
                receipt["ciphertext"]["filename"]=manifest["backup_id"]+"-"+receipt["kind"]+".age"
            result=run(catalog([row],now=when),now=when)
            self.assertNotEqual("unknown",result["status"])
            self.assertFalse(result["external_verified"])
            self.assertFalse(result["restore_verified"])
        finally:
            fixture.doCleanups()


class CompletionOrderingTests(unittest.TestCase):
    def test_monthly_uses_first_qualification_completion_not_first_start(self):
        cat=catalog()
        cat["items"][1]["external_completed_at"]="2026-11-20T00:00:00+00:00"
        result=run(cat)
        self.assertEqual(backup_key("2026-11-02T00:00:00+00:00"),
                         result["monthly"]["selections"]["2026-11"]["backup_key"])

    def test_catalog_older_than_previous_state_refused(self):
        previous=run()["next_state"]
        cat=catalog(now="2026-11-24T23:59:59+00:00")
        self.assertIn("TIME_REVERSED",run(cat,previous=previous)["blockers"])

    def test_manifest_byte_limit(self):
        cat=catalog()
        cat["items"][0]["manifest_json"]="x"*(r.MAX_MANIFEST+1)
        self.assertEqual("unknown",run(cat)["status"])


class FirstDayPolicyTests(unittest.TestCase):
    def test_first_day_only_policy_accepts_late_completed_first_day(self):
        cat=catalog()
        cat["items"][1]["external_completed_at"]="2026-11-20T00:00:00+00:00"
        result=run(cat,policy(first_day_fallback=False))
        self.assertEqual(backup_key("2026-11-01T00:00:00+00:00"),
                         result["monthly"]["selections"]["2026-11"]["backup_key"])


class ShutdownEvidenceTests(unittest.TestCase):
    def test_forced_shutdown_or_undrained_work_refused(self):
        for field,value in (("api_forced",True),("background_drained",False),
                            ("http_drained",False),("other_writers_fenced",False),
                            ("api_oom_killed",True),("shutdown_policy_verified",False)):
            cat=catalog()
            row=cat["items"][0]
            manifest=json.loads(row["manifest_json"])
            manifest["execution"][field]=value
            row["manifest_json"]=json.dumps(manifest)
            digest=hashlib.sha256(row["manifest_json"].encode()).hexdigest()
            row["publication"]["manifest_sha256"]=digest
            row["verification"]["manifest_sha256"]=digest
            self.assertIn("MANIFEST_INVALID",run(cat)["blockers"])


class FinalReviewTests(unittest.TestCase):
    def test_historical_monthly_missing_months_hold_expired_selection(self):
        cat=catalog()
        cat["items"].append(item("2026-05-01T00:00:00+00:00"))
        result=run(cat)
        self.assertIn("MONTHLY_PROTECTED",details(result,"2026-05-01T00:00:00+00:00")["reasons"])
        self.assertEqual("blocked",details(result,"2026-05-01T00:00:00+00:00")["classification"])

    def test_december_without_new_month_preserves_june(self):
        cat=catalog([item(f"2026-{month:02d}-01T00:00:00+00:00") for month in range(6,12)],
                    now="2026-12-01T00:00:00+00:00")
        result=run(cat,now="2026-12-01T00:00:00+00:00")
        self.assertIn("CURRENT_MONTHLY_MISSING",result["blockers"])
        self.assertEqual(0,result["counts"]["candidate"])

    def test_late_upload_does_not_displace_latest_recovery_generations(self):
        cat=catalog()
        for row in cat["items"][2:4]:
            row["external_completed_at"]="2026-11-24T00:00:00+00:00"
        result=run(cat)
        for location in ("local","external"):
            for day in (3,4):
                row=details(result,f"2026-11-{day:02d}T00:00:00+00:00",location=location)
                self.assertIn("MINIMUM_COMPLETE_SET",row["reasons"])
        self.assertIn("LATEST_COMPONENT",details(result,"2026-11-04T00:00:00+00:00")["reasons"])

    def test_truncated_selection_state_refused(self):
        state=run()["next_state"]
        state["selections"].clear()
        self.assertIn("STATE_INVALID",run(previous=state)["blockers"])

    def test_truncated_observation_state_refused(self):
        state=run()["next_state"]
        state["observations"].clear()
        self.assertIn("STATE_INVALID",run(previous=state)["blockers"])

    def test_changed_stable_completion_refused_on_reload(self):
        state=run()["next_state"]
        cat=catalog()
        for row in cat["items"][2:4]:
            row["completed_at"]=row["published_at"]=row["external_completed_at"]="2026-11-24T00:00:00+00:00"
        self.assertIn("OBSERVATION_CHANGED",run(cat,previous=state)["blockers"])

    def test_conflicting_publication_times_in_one_catalog_refused(self):
        cat=catalog()
        cat["items"][0]["completed_at"]=cat["items"][0]["published_at"]="2026-11-01T00:00:01+00:00"
        cat["items"][0]["external_completed_at"]="2026-11-01T00:00:01+00:00"
        self.assertIn("OBSERVATION_CHANGED",run(cat)["blockers"])

    def test_external_completion_cannot_advance_every_poll(self):
        state=run()["next_state"]
        cat=catalog()
        for row in cat["items"][2:4]:
            row["external_completed_at"]="2026-11-24T00:00:00+00:00"
        self.assertIn("OBSERVATION_CHANGED",run(cat,previous=state)["blockers"])

    def test_first_external_completion_may_be_observed_once(self):
        cat=catalog()
        for row in cat["items"][2:4]:
            row["external_completed_at"]=None
        state=run(cat)["next_state"]
        complete=catalog()
        for row in complete["items"][2:4]:
            row["external_completed_at"]="2026-11-24T00:00:00+00:00"
        self.assertNotEqual("unknown",run(complete,previous=state)["status"])

    def test_listing_order_does_not_change_fingerprint_or_plan(self):
        first=run()
        cat=catalog()
        cat["items"].reverse()
        for row in cat["items"]:
            for field in ("kinds","files","receipts","ciphertexts"):
                row[field].reverse()
        second=run(cat)
        self.assertEqual(first["inventory_fingerprint"],second["inventory_fingerprint"])
        self.assertEqual(first["plan_id"],second["plan_id"])

    def test_order_only_change_between_snapshots_is_not_replacement(self):
        class Reordered(r.SyntheticInventory):
            def snapshot(self,budget):
                value=super().snapshot(budget)
                self.value["items"].reverse()
                return value
        result=r.plan(policy(),adapter=Reordered(catalog()),now=NOW,simulate=True)
        self.assertEqual("simulated_plan",result["status"])

    def test_first_eligible_december_b_then_late_created_a(self):
        b_date="2026-12-02T00:00:00+00:00"
        initial=catalog([item(b_date),item("2026-11-01T00:00:00+00:00")],
                        now="2026-12-02T12:00:00+00:00")
        first=run(initial,now="2026-12-02T12:00:00+00:00")
        a=item("2026-12-01T00:00:00+00:00")
        a["external_completed_at"]="2026-12-03T00:00:00+00:00"
        later=catalog(initial["items"]+[a],now="2026-12-04T00:00:00+00:00")
        result=run(later,previous=first["next_state"],now="2026-12-04T00:00:00+00:00")
        self.assertEqual(backup_key(b_date),result["monthly"]["selections"]["2026-12"]["backup_key"])
        self.assertEqual(first["monthly"]["selections"]["2026-12"],result["monthly"]["selections"]["2026-12"])

    def test_completion_month_does_not_reclassify_creation_month(self):
        row=item("2026-11-30T12:00:00+00:00")
        row["external_completed_at"]="2026-12-01T12:00:00+00:00"
        result=run(catalog([row],now="2026-12-02T00:00:00+00:00"),now="2026-12-02T00:00:00+00:00")
        self.assertIn("2026-11",result["monthly"]["selections"])
        self.assertNotIn("2026-12",result["monthly"]["selections"])

    def test_equal_qualification_times_use_creation_then_id(self):
        rows=[item("2026-11-02T00:00:00+00:00"),item("2026-11-01T00:00:00+00:00")]
        for row in rows:
            row["external_completed_at"]="2026-11-24T00:00:00+00:00"
        result=run(catalog(rows))
        self.assertEqual(backup_key("2026-11-01T00:00:00+00:00"),
                         result["monthly"]["selections"]["2026-11"]["backup_key"])

    def test_rehashed_incomplete_plan_refused(self):
        for key in ("counts","details","next_state","operational_blockers"):
            value=run()
            value.pop(key)
            value["plan_id"]=r.seal({k:v for k,v in value.items() if k!="plan_id"})
            with self.subTest(key=key),self.assertRaises(r.RetentionError):
                r.revalidate_proposal(value,now=NOW,inventory_fingerprint=value["inventory_fingerprint"],policy=policy())

    def test_rehashed_detail_count_mismatch_refused(self):
        for mutation in ("drop","count","executable","flag"):
            value=run()
            if mutation=="drop":value["details"].pop()
            if mutation=="count":value["counts"]["candidate"]+=1
            if mutation=="executable":value["details"][0]["executable"]=True
            if mutation=="flag":value["restore_verified"]=True
            value["plan_id"]=r.seal({k:v for k,v in value.items() if k!="plan_id"})
            with self.subTest(mutation=mutation),self.assertRaises(r.RetentionError):
                r.revalidate_proposal(value,now=NOW,inventory_fingerprint=value["inventory_fingerprint"],policy=policy())

    def test_current_policy_change_refuses_old_plan(self):
        value=run()
        with self.assertRaises(r.RetentionError):
            r.revalidate_proposal(value,now=NOW,inventory_fingerprint=value["inventory_fingerprint"],
                                  policy=policy(min_complete_sets=3))

    def test_monthly_state_change_refuses_old_plan(self):
        value=run()
        with self.assertRaises(r.RetentionError):
            r.revalidate_proposal(value,now=NOW,inventory_fingerprint=value["inventory_fingerprint"],
                                  policy=policy(),previous=value["next_state"])

    def test_even_coherently_rehashed_plan_cannot_authorize_delete(self):
        value=run()
        value["state_status"]="loaded"
        value["plan_id"]=r.seal({k:v for k,v in value.items() if k!="plan_id"})
        checked=r.revalidate_proposal(value,now=NOW,inventory_fingerprint=value["inventory_fingerprint"],policy=policy())
        self.assertFalse(checked["executable"])
        self.assertFalse(checked["operational_evidence_verified"])

    def test_plan_unknown_extra_field_refused(self):
        value=run()
        value["extra"]="untrusted"
        value["plan_id"]=r.seal({k:v for k,v in value.items() if k!="plan_id"})
        with self.assertRaises(r.RetentionError):
            r.revalidate_proposal(value,now=NOW,inventory_fingerprint=value["inventory_fingerprint"],policy=policy())

    def test_microsecond_daily_boundaries(self):
        for days,kind in ((7,"pdf"),(14,"db")):
            for micros,expected in ((-1,False),(0,False),(1,True)):
                when=(dt.datetime.fromisoformat(NOW)-dt.timedelta(days=days,microseconds=micros)).isoformat()
                cat=catalog()
                cat["items"].append(item(when))
                self.assertEqual(expected,details(run(cat),when,kind)["expired"])

    def test_datetime_ttl_outside_supported_range_is_refused(self):
        now="9998-12-31T23:59:59+00:00"
        self.assertEqual("unknown",run(catalog([],now=now),now=now)["status"])

    def test_metadata_input_size_boundaries(self):
        for limit in (r.MAX_INPUT,r.MAX_MANIFEST,r.MAX_RECEIPT):
            for length in (limit-1,limit):
                raw=b" "*(length-2)+b"{}"
                self.assertEqual({},r.json_value(raw,limit))
            with self.assertRaises(r.RetentionError):
                r.json_value(b" "*(limit-1)+b"{}",limit)

    def test_catalog_count_boundary(self):
        base=catalog([{}]*256)
        self.assertEqual(256,len(r.catalog_from(base,r.timestamp(NOW),policy())["items"]))
        base["items"].append({})
        with self.assertRaises(r.RetentionError):
            r.catalog_from(base,r.timestamp(NOW),policy())

    def test_deadline_mid_inventory_discards_all_proposals(self):
        ticks=[0]
        def clock():
            ticks[0]+=1
            return 0 if ticks[0]<7 else 11
        result=run(clock=clock)
        self.assertIn("DEADLINE",result["blockers"])
        self.assertEqual([],result["details"])
        self.assertIsNone(result["next_state"])

    def test_cancellation_mid_inventory_discards_all_proposals(self):
        checks=[0]
        def cancelled():
            checks[0]+=1
            return checks[0]>=7
        result=run(cancelled=cancelled)
        self.assertIn("CANCELLED",result["blockers"])
        self.assertIsNone(result["plan_id"])

    def test_all_candidates_together_leave_two_distinct_generations_per_location(self):
        result=run()
        for location in ("local","external"):
            survivors={}
            for row in result["details"]:
                if row["location"]==location and row["classification"]!="candidate":
                    survivors.setdefault(row["backup_key"],set()).add(row["kind"])
            full={key for key,kinds in survivors.items() if kinds=={"db","pdf"}}
            self.assertGreaterEqual(len(full),2)


class FinalResourceContractTests(unittest.TestCase):
    def test_detail_limit_exact_and_one_component_over(self):
        rows=[item((dt.datetime(2026,11,1,tzinfo=dt.timezone.utc)+dt.timedelta(hours=i)).isoformat())
              for i in range(64)]
        at=run(catalog(rows))
        self.assertEqual(128,len(at["details"]))
        self.assertFalse(at["details_truncated"])
        rows.append(item("2026-11-20T00:00:00+00:00",kinds=["db"]))
        over=run(catalog(rows))
        self.assertTrue(over["details_truncated"])
        self.assertEqual(0,over["counts"]["candidate"])
        self.assertIn("DETAILS_LIMIT_REQUIRES_REVALIDATION",over["blockers"])

    def test_output_size_exact_and_one_byte_over(self):
        for length in (r.MAX_OUTPUT-1,r.MAX_OUTPUT):
            value={"x":"a"*(length-8)}
            self.assertEqual(length,len(r.render(value).encode()))
        with self.assertRaises(r.RetentionError):
            r.render({"x":"a"*(r.MAX_OUTPUT-7)})

    def test_json_depth_exact_boundary(self):
        for depth in (47,48):
            self.assertIsInstance(r.json_value(b"["*depth+b"]"*depth),list)
        with self.assertRaises(r.RetentionError):
            r.json_value(b"["*49+b"]"*49)

    def test_coherent_synthetic_metadata_rewrite_never_becomes_authentic_evidence(self):
        cat=catalog()
        for row in cat["items"][2:4]:
            manifest=json.loads(row["manifest_json"])
            manifest["database"]["sha256"]="e"*64
            row["files"][0]["sha256"]="e"*64
            row["manifest_json"]=json.dumps(manifest)
            digest=hashlib.sha256(row["manifest_json"].encode()).hexdigest()
            row["verification"]["manifest_sha256"]=digest
            row["publication"]["manifest_sha256"]=digest
            for receipt in row["receipts"]:
                receipt["source_manifest_sha256"]=digest
        result=run(cat)
        self.assertEqual("simulated_plan",result["status"])
        for flag in ("external_verified","restore_verified","cryptographic_verification","executable"):
            self.assertFalse(result[flag])


if __name__ == "__main__":
    unittest.main()

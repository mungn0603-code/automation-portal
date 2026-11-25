"""F19 synthetic tests. No Docker, database, network or real service is used."""
import contextlib
import copy
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import signal
import time
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("f19_backup", Path(__file__).resolve().parents[2] / "ops/backup.py")
b = importlib.util.module_from_spec(spec)
spec.loader.exec_module(b)
pg = b.pg
NAME = "a" * 32 + ".pdf"


class FakeServices(b.ServiceControl):
    def __init__(self):
        self.events = []
        self.running = True
        self.initially_running = True
        self.healthy = True
        self.stop_error = None
        self.stop_after_error = False
        self.shutdown_error = None
        self.restart_error = None
        self.restart_ok = True
        self.health_ok = True
        self.pg_ok = True
        self.receipt = None
        self.evidence = {"state": "exited", "exit_code": 0, "oom_killed": False, "forced": False,
                         "reason": "requested_sigterm", "policy_verified": True, "http_drained": True,
                         "background_drained": True, "other_writers_fenced": True, "evidence_id": "e" * 64}

    def initial_api(self, cfg):
        self.events.append("initial_api")
        return {"api_id": "1" * 64, "running": self.initially_running, "healthy": self.healthy}

    def postgres_running(self, cfg):
        self.events.append("postgres_check")
        return self.pg_ok

    def request_api_stop(self, cfg, api_id, run_id):
        self.events.append("stop_api")
        owned = self.stop_error is None or self.stop_after_error
        self.receipt = {"api_id": api_id, "run_id": run_id, "owned": owned, "unchanged": not owned}
        if owned: self.running = False
        if self.stop_error: raise self.stop_error
        return self.receipt

    def stop_receipt(self, cfg, api_id, run_id, *, timeout):
        self.events.append("reconcile")
        return self.receipt

    def shutdown_result(self, cfg, receipt):
        self.events.append("shutdown_evidence")
        if self.shutdown_error: raise self.shutdown_error
        return dict(self.evidence)

    def api_still_stopped(self, cfg, receipt):
        self.events.append("stopped_check")
        return not self.running

    def restart_api(self, cfg, receipt, *, timeout):
        self.events.append("restart_api")
        if self.restart_error: raise self.restart_error
        if self.restart_ok:
            self.running = True
            if hasattr(self, "on_restart"): self.on_restart()
        return self.restart_ok

    def api_healthy(self, cfg, receipt, *, timeout):
        self.events.append("health_api")
        return self.health_ok and self.running


class SyntheticController(b.APIStopController):
    def __init__(self, *, clock=b.time.monotonic):
        super().__init__(FakeServices(), clock=clock)
        self.calls = 0
        self.reject_at = None
        self.exit_failure = False

    def check(self):
        self.calls += 1
        if self.calls == self.reject_at:
            b.fail("CONSISTENCY_LOST")
        super().check()

    @contextlib.contextmanager
    def window(self, cfg, *, journal):
        with super().window(cfg, journal=journal) as lease:
            yield lease
        if self.exit_failure:
            b.fail("CONSISTENCY_RELEASE_FAILED")


class BackupTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        self.docs = self.root / "pdf"
        self.dest = self.root / "backup"
        self.db = self.root / "db"
        for path in (self.docs, self.dest, self.db):
            path.mkdir(mode=0o700)
        (self.docs / NAME).write_bytes(b"%PDF-1.7\nsynthetic\n")
        self.env = self.root / "deployment.env"
        self.env.write_text("POSTGRES_PASSWORD=synthetic-only\n", encoding="utf-8")
        self.compose = self.root / "compose.yaml"
        self.compose.write_text("services: {}\n", encoding="utf-8")
        self.config = self.root / "backup.json"
        self.cfg = {"compose_files": [str(self.compose)], "project_name": "f19-isolated",
                    "env_file": str(self.env), "documents_dir": str(self.docs), "backup_root": str(self.dest),
                    "source_commit": "a" * 40, "database_estimate_bytes": 1024, "reserve_bytes": 1024}
        self.save_config()
        self.model = {"name": "f19-isolated", "services": {
            "api": {"volumes": [{"type": "bind", "source": str(self.docs), "target": "/data/documents"}]},
            "db": {"image": "postgres:17", "environment": {"POSTGRES_DB": "testdb", "POSTGRES_USER": "test", "POSTGRES_PASSWORD": "synthetic-only"},
                   "volumes": [{"type": "bind", "source": str(self.db), "target": "/var/lib/postgresql/data"}]}}}
        self.control = SyntheticController()
        # Fail any accidental Docker/subprocess launch. Specific tests mock the boundary.
        self.command = patch.object(pg, "command", side_effect=AssertionError("Unexpected external command"))
        self.command.start()
        self.addCleanup(self.command.stop)
        self.git = patch.object(b, "tool_version", return_value={"commit": "b" * 40,
                    "files": {"ops/backup.py": "c" * 64, "ops/postgres.py": "d" * 64}})
        self.git.start()
        self.addCleanup(self.git.stop)

    def save_config(self):
        self.config.write_text(json.dumps(self.cfg), encoding="utf-8")

    def fake_backup(self, stage, **kwargs):
        self.control.check()
        self.assertTrue(kwargs["quiet"])
        path = stage / "postgres_20260101T000000Z_1234abcd.dump"
        self.control.services.events.append("dump")
        path.write_bytes(b"PGDMP synthetic fixture")
        metadata = {"format": "postgres-custom", "created_at_utc": "2026-01-01T00:00:00+00:00",
                    "image": "postgres:17", "archive_sha256": b.file_info(path)["sha256"],
                    "archive_bytes": path.stat().st_size, "archive_entries": 1,
                    "host_pg_version": "17", "schema_sha256": "a" * 64, "data_sha256": "b" * 64,
                    "source_state": {"bind_source": str(self.db)}, "source_database": "private-name"}
        pg.write_json(Path(str(path) + ".json"), metadata)
        return path, metadata

    def fake_finalize(self, path, metadata, **kwargs):
        self.assertFalse(self.control.active)
        self.assertTrue(self.control.services.running)
        self.control.services.events.append("finalize_dump")
        return metadata

    @contextlib.contextmanager
    def creation(self, **kwargs):
        with patch.object(pg.ComposeTarget, "model", return_value=self.model), \
                patch.object(pg, "backup", side_effect=kwargs.get("backup", self.fake_backup)), \
                patch.object(pg, "finalize_backup", side_effect=self.fake_finalize):
            yield

    def make_bundle(self):
        with self.creation():
            return b.create(self.config, controller=self.control)

    def manifest(self, bundle, update):
        path = bundle / "manifest.json"
        value = json.loads(path.read_text(encoding="utf-8"))
        update(value)
        path.write_text(json.dumps(value), encoding="utf-8")

    def assert_no_complete(self):
        self.assertFalse(any(b.ID.fullmatch(p.name) for p in self.dest.iterdir()))

    def failed_state(self):
        stage = max(self.dest.glob(".*.incomplete"), key=lambda p: p.stat().st_mtime_ns)
        return stage, json.loads((stage / "run-state.json").read_text(encoding="utf-8"))

    def test_service_choreography_and_postprocessing_order(self):
        bundle = self.make_bundle()
        events = self.control.services.events
        order = ["initial_api", "stop_api", "shutdown_evidence", "dump", "restart_api", "health_api", "finalize_dump"]
        positions = [events.index(event) for event in order]
        self.assertEqual(positions, sorted(positions))
        state = json.loads((bundle / "run-state.json").read_text(encoding="utf-8"))
        for flag in b.EXECUTION_FLAGS[:-2]: self.assertTrue(state[flag], flag)
        self.assertFalse(state["external_verified"])
        self.assertFalse(state["restore_verified"])
        self.assertTrue(state["stop_owned"])
        self.assertEqual(state["api_exit_code"], 0)
        self.assertFalse(state["api_oom_killed"])
        self.assertTrue(state["background_drained"])
        self.assertGreaterEqual(state["total_seconds"], state["api_downtime_seconds"])
        self.assertFalse(any(e.startswith(("stop_db", "restart_db", "stop_web", "stop_nlp")) for e in events))

    def test_api_stop_request_failure_does_not_capture_or_start_an_unmodified_api(self):
        self.control.services.stop_error = RuntimeError("request failed")
        with self.creation(), self.assertRaises(RuntimeError): b.create(self.config, controller=self.control)
        events = self.control.services.events
        self.assertNotIn("dump", events)
        self.assertNotIn("restart_api", events)
        self.assertTrue(self.control.services.running)
        self.assert_no_complete()

    def test_stop_request_failure_after_effect_reconciles_and_recovers_owned_api(self):
        self.control.services.stop_error = RuntimeError("reply lost")
        self.control.services.stop_after_error = True
        with self.creation(), self.assertRaises(RuntimeError): b.create(self.config, controller=self.control)
        self.assertTrue(self.control.services.running)
        self.assertIn("reconcile", self.control.services.events)
        self.assertIn("health_api", self.control.services.events)
        self.assert_no_complete()

    def test_unknown_stop_ownership_never_starts_an_unproven_api(self):
        self.control.services.stop_error = RuntimeError("unknown request result")
        self.control.services.stop_after_error = True
        with self.creation(), patch.object(self.control.services, "stop_receipt", return_value=None), self.assertRaisesRegex(b.BackupError, "BACKUP_AND_RECOVERY_FAILED"):
            b.create(self.config, controller=self.control)
        self.assertNotIn("restart_api", self.control.services.events)
        stage, state = self.failed_state()
        self.assertEqual(state["recovery_error"], "STOP_OWNERSHIP_UNKNOWN")
        self.assertFalse(state["api_healthcheck_success"])
        self.assertFalse(b.restore_plan(stage)["auto_recovery_enabled"])

    def test_disabled_service_protocol_has_no_real_control_implementation(self):
        controller = b.APIStopController(b.ServiceControl())
        with self.creation(), self.assertRaisesRegex(b.BackupError, "SERVICE_CONTROL_DISABLED"):
            b.create(self.config, controller=controller)
        self.assertNotIn("dump", self.control.services.events)
        self.assert_no_complete()

    def test_stop_timeout_recovers_api(self):
        self.control.services.shutdown_error = TimeoutError("stop timeout")
        with self.creation(), self.assertRaises(TimeoutError): b.create(self.config, controller=self.control)
        self.assertTrue(self.control.services.running)
        self.assertNotIn("dump", self.control.services.events)
        self.assert_no_complete()

    def test_forced_shutdown_and_oom_are_not_consistent_backups(self):
        for field, value in (("forced", True), ("oom_killed", True), ("exit_code", 137), ("reason", "unknown")):
            self.control = SyntheticController()
            self.control.services.evidence[field] = value
            with self.subTest(field=field), self.creation(), self.assertRaisesRegex(b.BackupError, "SHUTDOWN_UNVERIFIED"):
                b.create(self.config, controller=self.control)
            self.assertTrue(self.control.services.running)
            self.assertNotIn("dump", self.control.services.events)
        self.assert_no_complete()

    def test_exit_zero_without_async_and_writer_evidence_is_not_enough(self):
        for field in ("background_drained", "http_drained", "policy_verified", "other_writers_fenced"):
            self.control = SyntheticController()
            self.control.services.evidence[field] = False
            with self.subTest(field=field), self.creation(), self.assertRaisesRegex(b.BackupError, "SHUTDOWN_UNVERIFIED"):
                b.create(self.config, controller=self.control)
            self.assertTrue(self.control.services.running)
        self.assert_no_complete()

    def test_dump_failure_restores_api_and_records_primary_failure(self):
        with self.creation(backup=RuntimeError("dump failed")), self.assertRaises(RuntimeError):
            b.create(self.config, controller=self.control)
        stage, state = self.failed_state()
        self.assertTrue(state["api_restart_success"])
        self.assertTrue(state["api_healthcheck_success"])
        self.assertFalse(state["db_dump_success"])
        self.assertIsNotNone(state["backup_error"])
        self.assertIsNone(state["recovery_error"])
        self.assert_no_complete()

    def test_copy_failure_recovers_api(self):
        with self.creation(), patch.object(b, "copy_document", side_effect=OSError("copy failed")), self.assertRaises(OSError):
            b.create(self.config, controller=self.control)
        self.assertTrue(self.control.services.running)
        self.assertIn("health_api", self.control.services.events)
        self.assert_no_complete()

    def test_keyboard_interrupt_recovers_api_and_retains_journal(self):
        with self.creation(backup=KeyboardInterrupt()), self.assertRaises(KeyboardInterrupt):
            b.create(self.config, controller=self.control)
        stage, state = self.failed_state()
        self.assertTrue(state["api_healthcheck_success"])
        self.assertFalse(state["local_integrity_verified"])
        self.assert_no_complete()

    def test_restart_failure_is_separate_and_prevents_finalization(self):
        self.control.services.restart_ok = False
        with self.creation(), self.assertRaisesRegex(b.BackupError, "API_RESTART_FAILED"):
            b.create(self.config, controller=self.control)
        stage, state = self.failed_state()
        self.assertEqual(state["recovery_error"], "API_RESTART_FAILED")
        self.assertIsNone(state["backup_error"])
        self.assertFalse(state["api_restart_success"])
        self.assertFalse(state["local_integrity_verified"])
        self.assertNotIn("finalize_dump", self.control.services.events)
        self.assert_no_complete()

    def test_backup_and_recovery_failure_are_both_retained(self):
        self.control.services.restart_error = RuntimeError("private restart error")
        with self.creation(backup=RuntimeError("private dump error")), self.assertRaisesRegex(b.BackupError, "BACKUP_AND_RECOVERY_FAILED"):
            b.create(self.config, controller=self.control)
        stage, state = self.failed_state()
        self.assertEqual(state["backup_error"], "BACKUP_FAILED")
        self.assertEqual(state["recovery_error"], "API_RESTART_FAILED")
        self.assertNotIn("private", (stage / "run-state.json").read_text(encoding="utf-8"))
        self.assert_no_complete()

    def test_api_health_failure_prevents_finalization(self):
        self.control.services.health_ok = False
        with self.creation(), self.assertRaisesRegex(b.BackupError, "API_HEALTHCHECK_FAILED"):
            b.create(self.config, controller=self.control)
        stage, state = self.failed_state()
        self.assertTrue(state["api_restart_success"])
        self.assertFalse(state["api_healthcheck_success"])
        self.assertFalse(state["local_integrity_verified"])
        self.assert_no_complete()

    def test_initially_stopped_api_is_not_started(self):
        self.control.services.initially_running = False
        self.control.services.running = False
        with self.creation(), self.assertRaisesRegex(b.BackupError, "API_INITIALLY_STOPPED"):
            b.create(self.config, controller=self.control)
        self.assertEqual(self.control.services.events, ["initial_api"])
        stage, state = self.failed_state()
        self.assertEqual(state["api_initial_state"], "stopped")
        self.assertFalse(state["stop_intent"])
        self.assert_no_complete()

    def test_postgres_unhealthy_never_stops_api(self):
        self.control.services.pg_ok = False
        with self.creation(), self.assertRaisesRegex(b.BackupError, "INITIAL_SERVICE_UNHEALTHY"):
            b.create(self.config, controller=self.control)
        self.assertNotIn("stop_api", self.control.services.events)
        self.assertNotIn("restart_api", self.control.services.events)

    def test_manifest_validation_failure_happens_after_api_recovery(self):
        original = b.verify
        def invalid(*args, **kwargs):
            self.assertTrue(self.control.services.running)
            self.assertIn("health_api", self.control.services.events)
            b.fail("INVALID_MANIFEST")
        with self.creation(), patch.object(b, "verify", side_effect=invalid), self.assertRaises(b.BackupError):
            b.create(self.config, controller=self.control)
        self.assert_no_complete()

    def test_original_pdf_may_change_after_recovery_without_changing_the_copy(self):
        old = (self.docs / NAME).read_bytes()
        self.control.services.on_restart = lambda: (self.docs / NAME).unlink()
        bundle = self.make_bundle()
        self.assertEqual((bundle / "documents" / NAME).read_bytes(), old)
        self.assertTrue(b.verify(bundle)["integrity_verified"])

    def test_captured_copy_tamper_after_recovery_is_detected(self):
        def corrupt():
            path = next(self.dest.glob(".*.incomplete")) / "documents" / NAME
            path.write_bytes(b"changed")
        self.control.services.on_restart = corrupt
        with self.creation(), self.assertRaisesRegex(b.BackupError, "CAPTURED_DOCUMENT_CHECKSUM_MISMATCH"):
            b.create(self.config, controller=self.control)
        self.assert_no_complete()

    def test_api_downtime_and_total_time_are_separate(self):
        stop_clock = iter((10.0, 30.0))
        full_clock = iter((0.0, 50.0, 60.0))
        self.control = SyntheticController(clock=lambda: next(stop_clock))
        with self.creation(): bundle = b.create(self.config, controller=self.control, clock=lambda: next(full_clock))
        state = json.loads((bundle / "run-state.json").read_text(encoding="utf-8"))
        self.assertEqual(state["api_downtime_seconds"], 20.0)
        self.assertEqual(state["total_seconds"], 60.0)

    def test_persistent_stop_intent_has_a_non_executing_recovery_plan(self):
        with self.creation(backup=KeyboardInterrupt()), self.assertRaises(KeyboardInterrupt):
            b.create(self.config, controller=self.control)
        stage, state = self.failed_state()
        plan = b.restore_plan(stage)
        self.assertEqual(plan["plan_type"], "service_recovery_only")
        self.assertFalse(plan["data_restore_allowed"])
        self.assertFalse(plan["auto_recovery_enabled"])
        self.assertFalse(plan["bundle_integrity_verified"])
        self.assertFalse(plan["restore_verified"])

    def test_journal_disk_failure_does_not_bypass_api_recovery(self):
        update = b.RunJournal.update
        def broken(journal, **values):
            if "stop_api" in self.control.services.events:
                raise OSError("journal disk full")
            return update(journal, **values)
        with self.creation(), patch.object(b.RunJournal, "update", broken), self.assertRaises(Exception):
            b.create(self.config, controller=self.control)
        self.assertTrue(self.control.services.running)
        self.assertIn("health_api", self.control.services.events)
        self.assert_no_complete()

    def test_normal_bundle_and_restore_plan(self):
        bundle = self.make_bundle()
        self.assertEqual(b.file_info(bundle / "documents" / NAME), b.file_info(self.docs / NAME))
        result = b.verify(bundle)
        self.assertTrue(result["integrity_verified"])
        self.assertFalse(result["restore_verified"])
        self.assertFalse(result["external_verified"])
        self.assertFalse(b.restore_plan(bundle)["execution_performed"])
        self.assertFalse(self.control.active)
        self.assertEqual(self.control.calls >= 5, True)

    def test_cli_without_adapter_cannot_start_database_or_assert_consistency(self):
        with patch.object(pg, "backup") as backup, contextlib.redirect_stderr(io.StringIO()) as err:
            self.assertEqual(b.main(["create", "--config", str(self.config)]), 1)
        backup.assert_not_called()
        self.assertIn("CONSISTENCY_ADAPTER_UNAVAILABLE", err.getvalue())
        self.assertEqual(list(self.dest.iterdir()), [])

    def test_config_cannot_claim_consistency(self):
        self.cfg["consistency_verified"] = True
        self.save_config()
        with self.assertRaisesRegex(b.BackupError, "INVALID_CONFIG_KEYS"):
            b.create(self.config, controller=self.control)

    def test_real_tool_version_records_head_and_current_file_hashes(self):
        self.git.stop()
        version = b.tool_version()
        self.assertRegex(version["commit"], r"^[0-9a-f]{40}$")
        self.assertEqual(version["files"]["ops/backup.py"], b.file_info(b.ROOT / "ops/backup.py")["sha256"])
        self.assertEqual(version["files"]["ops/postgres.py"], b.file_info(b.ROOT / "ops/postgres.py")["sha256"])

    def test_source_sha_validation(self):
        for value in ("main", "A" * 40, "a" * 39, "a" * 40 + ";cmd"):
            self.cfg["source_commit"] = value
            self.save_config()
            with self.assertRaises(b.BackupError): b.load_config(self.config)

    def test_absolute_paths_required(self):
        self.cfg["documents_dir"] = "relative"
        self.save_config()
        with self.assertRaises(b.BackupError): b.load_config(self.config)

    def test_registered_worktree_paths_are_read_without_git_mutations(self):
        self.assertIn(b.ROOT, b.worktree_roots())

    def test_backup_root_cannot_overlap_other_worktree(self):
        with patch.object(b, "worktree_roots", return_value=[self.dest]):
            with self.assertRaisesRegex(b.BackupError, "OVERLAPS_WORKTREE"):
                b.load_config(self.config)

    def test_backup_root_cannot_overlap_document_source(self):
        self.cfg["backup_root"] = str(self.docs)
        self.save_config()
        with self.assertRaisesRegex(b.BackupError, "OVERLAPS_SOURCE"): b.load_config(self.config)

    def test_wrong_api_storage_is_rejected(self):
        self.model["services"]["api"]["volumes"][0]["source"] = str(self.db)
        with self.creation(), self.assertRaisesRegex(b.BackupError, "DOCUMENT_SOURCE_MISMATCH"):
            b.create(self.config, controller=self.control)
        self.assert_no_complete()

    def test_database_backup_failure_preserves_incomplete(self):
        with self.creation(backup=RuntimeError("secret-do-not-copy")), self.assertRaises(RuntimeError):
            b.create(self.config, controller=self.control)
        stage = next(self.dest.glob(".*.incomplete"))
        self.assertIn("BACKUP_FAILED", (stage / "failure.json").read_text(encoding="utf-8"))
        self.assertNotIn("secret-do-not-copy", (stage / "failure.json").read_text(encoding="utf-8"))
        self.assert_no_complete()
        with b.BundleLock(self.dest): pass

    def test_pdf_copy_failure(self):
        with self.creation(), patch.object(b, "copy_document", side_effect=OSError("private detail")), self.assertRaises(OSError):
            b.create(self.config, controller=self.control)
        self.assert_no_complete()

    def test_configuration_changes_during_backup_are_rejected(self):
        def changed(stage, **kwargs):
            result = self.fake_backup(stage, **kwargs)
            self.env.write_text("POSTGRES_PASSWORD=changed-synthetic\n", encoding="utf-8")
            return result
        with self.creation(backup=changed), self.assertRaisesRegex(b.BackupError, "CONFIGURATION_CHANGED"):
            b.create(self.config, controller=self.control)
        self.assert_no_complete()

    def test_document_changed_during_backup(self):
        def changed(stage, **kwargs):
            result = self.fake_backup(stage, **kwargs)
            (self.docs / NAME).write_bytes(b"changed")
            return result
        with self.creation(backup=changed), self.assertRaises(b.BackupError):
            b.create(self.config, controller=self.control)
        self.assert_no_complete()

    def test_document_deleted_during_backup(self):
        def changed(stage, **kwargs):
            result = self.fake_backup(stage, **kwargs)
            (self.docs / NAME).unlink()
            return result
        with self.creation(backup=changed), self.assertRaises(OSError):
            b.create(self.config, controller=self.control)
        self.assert_no_complete()

    def test_document_added_during_backup(self):
        def changed(stage, **kwargs):
            result = self.fake_backup(stage, **kwargs)
            (self.docs / ("b" * 32 + ".pdf")).write_bytes(b"new")
            return result
        with self.creation(backup=changed), self.assertRaisesRegex(b.BackupError, "DOCUMENTS_CHANGED"):
            b.create(self.config, controller=self.control)

    def test_consistency_lost(self):
        self.control.reject_at = 3
        with self.creation(), self.assertRaisesRegex(b.BackupError, "CONSISTENCY_LOST"):
            b.create(self.config, controller=self.control)
        self.assert_no_complete()

    def test_controller_release_failure_never_publishes(self):
        self.control.exit_failure = True
        with self.creation(), self.assertRaises(b.BackupError):
            b.create(self.config, controller=self.control)
        self.assert_no_complete()
        stage = next(self.dest.glob(".*.incomplete"))
        with self.assertRaises(b.BackupError): b.verify(stage)
        self.assertEqual(json.loads((stage / "status.json").read_text(encoding="utf-8")), b.states())

    def test_no_controller_does_not_trust_stable_files(self):
        with self.assertRaisesRegex(b.BackupError, "CONSISTENCY_ADAPTER_UNAVAILABLE"):
            b.create(self.config)

    def test_database_checksum_mismatch(self):
        def corrupt(stage, **kwargs):
            archive, metadata = self.fake_backup(stage, **kwargs)
            archive.write_bytes(b"X" + archive.read_bytes()[1:])
            return archive, metadata
        with self.creation(backup=corrupt), self.assertRaisesRegex(b.BackupError, "DATABASE_CHECKSUM"):
            b.create(self.config, controller=self.control)

    def test_pdf_checksum_mismatch(self):
        bundle = self.make_bundle()
        (bundle / "documents" / NAME).write_bytes(b"corrupt")
        with self.assertRaisesRegex(b.BackupError, "CHECKSUM_MISMATCH"): b.verify(bundle)

    def test_database_corruption(self):
        bundle = self.make_bundle()
        (bundle / "database.dump").write_bytes(b"corrupt")
        with self.assertRaises(b.BackupError): b.verify(bundle)

    def test_manifest_status_tamper(self):
        bundle = self.make_bundle()
        self.manifest(bundle, lambda m: m["status"].update(restore_verified=True))
        with self.assertRaises(b.BackupError): b.verify(bundle)

    def test_manifest_boolean_is_not_integer(self):
        bundle = self.make_bundle()
        self.manifest(bundle, lambda m: m["status"].update(local_complete=1))
        with self.assertRaises(b.BackupError): b.verify(bundle)

    def test_completed_bundle_requires_consistent_execution_phase_and_ownership(self):
        bundle = self.make_bundle()
        for field, value in (("phase", "failed"), ("stop_owned", False), ("api_initial_state", "stopped")):
            original_manifest = (bundle / "manifest.json").read_bytes()
            original_journal = (bundle / "run-state.json").read_bytes()
            self.manifest(bundle, lambda m: m["execution"].update({field: value}))
            state = json.loads(original_journal)
            state[field] = value
            (bundle / "run-state.json").write_text(json.dumps(state), encoding="utf-8")
            with self.subTest(field=field), self.assertRaises(b.BackupError): b.verify(bundle)
            (bundle / "manifest.json").write_bytes(original_manifest)
            (bundle / "run-state.json").write_bytes(original_journal)

    def test_missing_file(self):
        bundle = self.make_bundle()
        (bundle / "documents" / NAME).unlink()
        with self.assertRaises(OSError): b.verify(bundle)

    def test_extra_file(self):
        bundle = self.make_bundle()
        (bundle / "extra").write_bytes(b"extra")
        with self.assertRaisesRegex(b.BackupError, "FILE_SET_MISMATCH"): b.verify(bundle)

    def test_extra_directory(self):
        bundle = self.make_bundle()
        (bundle / "unexpected").mkdir()
        with self.assertRaisesRegex(b.BackupError, "UNEXPECTED_DIRECTORY"): b.verify(bundle)

    def test_path_escape_variants(self):
        bundle = self.make_bundle()
        path = bundle / "manifest.json"
        original = path.read_bytes()
        for value in ("../outside.pdf", "/outside.pdf", "documents/../x", "C:/x", "documents\\x", "documents//x"):
            path.write_bytes(original)
            self.manifest(bundle, lambda m: m["documents"][0].update(path=value))
            with self.subTest(value=value), self.assertRaises(b.BackupError): b.verify(bundle)

    def test_duplicate_manifest_record(self):
        bundle = self.make_bundle()
        self.manifest(bundle, lambda m: m["documents"].append(copy.deepcopy(m["documents"][0])))
        with self.assertRaisesRegex(b.BackupError, "DUPLICATE_FILE_RECORD"): b.verify(bundle)

    def test_duplicate_json_keys(self):
        self.config.write_text('{"project_name":1,"project_name":2}', encoding="utf-8")
        with self.assertRaisesRegex(b.BackupError, "DUPLICATE_JSON_KEY"): b.load_config(self.config)

    def symlink(self, target, link, **kwargs):
        try: link.symlink_to(target, **kwargs)
        except OSError: self.skipTest("Windows symlink privilege unavailable")

    def test_source_symlink_rejected(self):
        original = self.docs / NAME
        target = self.root / "outside.pdf"
        original.rename(target)
        self.symlink(target, original)
        with self.creation(), self.assertRaises(b.BackupError): b.create(self.config, controller=self.control)

    def test_manifest_symlink_rejected(self):
        bundle = self.make_bundle()
        path = bundle / "manifest.json"
        outside = self.root / "manifest.json"
        path.rename(outside)
        self.symlink(outside, path)
        with self.assertRaises(b.BackupError): b.verify(bundle)

    def test_parent_directory_symlink_rejected(self):
        bundle = self.make_bundle()
        outside = self.root / "outside"
        (bundle / "documents").rename(outside)
        self.symlink(outside, bundle / "documents", target_is_directory=True)
        with self.assertRaises(b.BackupError): b.verify(bundle)

    def test_source_hard_link_rejected(self):
        os.link(self.docs / NAME, self.root / "linked.pdf")
        with self.creation(), self.assertRaises(b.BackupError): b.create(self.config, controller=self.control)

    def test_backup_hard_link_rejected(self):
        bundle = self.make_bundle()
        os.link(bundle / "database.dump", self.root / "linked.dump")
        with self.assertRaises(b.BackupError): b.verify(bundle)

    @unittest.skipUnless(hasattr(os, "mkfifo"), "POSIX special-file check")
    def test_fifo_rejected_without_open(self):
        (self.docs / NAME).unlink()
        os.mkfifo(self.docs / NAME)
        with self.creation(), self.assertRaises(b.BackupError): b.create(self.config, controller=self.control)

    def test_duplicate_execution(self):
        with b.BundleLock(self.dest):
            with self.assertRaisesRegex(b.BackupError, "BACKUP_ALREADY_RUNNING"):
                with b.BundleLock(self.dest): pass
        with b.BundleLock(self.dest): pass

    def test_disk_insufficient_before_dump(self):
        with self.creation(), patch.object(b.shutil, "disk_usage", return_value=shutil._ntuple_diskusage(100, 99, 1)), patch.object(pg, "backup") as backup:
            with self.assertRaisesRegex(b.BackupError, "INSUFFICIENT_DISK"): b.create(self.config, controller=self.control)
            backup.assert_not_called()
        self.assert_no_complete()

    def test_disk_insufficient_after_dump(self):
        with self.creation(), patch.object(b, "space", side_effect=[None, None, b.BackupError("INSUFFICIENT_DISK")]):
            with self.assertRaises(b.BackupError): b.create(self.config, controller=self.control)
        self.assert_no_complete()

    def test_interrupted_backup_retains_only_own_stage(self):
        foreign = self.dest / ".foreign.incomplete"
        foreign.mkdir()
        (foreign / "keep").write_bytes(b"keep")
        with self.creation(backup=KeyboardInterrupt()), self.assertRaises(KeyboardInterrupt):
            b.create(self.config, controller=self.control)
        self.assertEqual((foreign / "keep").read_bytes(), b"keep")
        stage = next(p for p in self.dest.glob(".*.incomplete") if p != foreign)
        self.assertTrue((stage / ".owner.json").is_file())
        self.assertTrue((stage / "failure.json").is_file())
        with b.BundleLock(self.dest): pass

    def test_existing_bundle_preserved_on_next_failure(self):
        bundle = self.make_bundle()
        before = (bundle / "manifest.json").read_bytes()
        with self.creation(backup=RuntimeError("failure")), self.assertRaises(RuntimeError):
            b.create(self.config, controller=self.control)
        self.assertEqual((bundle / "manifest.json").read_bytes(), before)
        self.assertTrue(b.verify(bundle)["integrity_verified"])

    def test_secret_and_absolute_path_not_in_cli_error(self):
        for action in ("verify", "restore-plan"):
            with patch.object(b, "verify", side_effect=RuntimeError("secret " + str(self.root))), contextlib.redirect_stderr(io.StringIO()) as err:
                self.assertEqual(b.main([action, str(self.root)]), 1)
            self.assertNotIn(str(self.root), err.getvalue())
            self.assertNotIn("secret", err.getvalue())

    def test_private_database_metadata_is_not_exported(self):
        bundle = self.make_bundle()
        text = (bundle / "database-metadata.json").read_text(encoding="utf-8")
        self.assertNotIn(str(self.db), text)
        self.assertNotIn("private-name", text)
        self.assertNotIn("synthetic-only", text)

    def test_restore_plan_checks_integrity_first(self):
        bundle = self.make_bundle()
        (bundle / "database.dump").write_bytes(b"bad")
        with self.assertRaises(b.BackupError): b.restore_plan(bundle)

    def test_version_declaration_is_not_deployment_proof(self):
        bundle = self.make_bundle()
        value = json.loads((bundle / "manifest.json").read_text(encoding="utf-8"))
        self.assertFalse(value["source"]["deployment_version_verified"])
        self.assertFalse(value["license_review_complete"])

    def test_seed_files_are_not_silently_treated_as_uploaded_files(self):
        (self.docs / "seed").mkdir()
        with self.creation(), self.assertRaises(b.BackupError): b.create(self.config, controller=self.control)

    def test_empty_document_directory_is_supported(self):
        (self.docs / NAME).unlink()
        self.assertTrue(b.verify(self.make_bundle())["integrity_verified"])

    def test_client_policy_is_separate_from_execution_and_recovery(self):
        bundle = self.make_bundle()
        manifest = json.loads((bundle / "manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(manifest["policy"]["schedule"], "02:30")
        self.assertEqual(manifest["policy"]["external_database_days"], 14)
        self.assertEqual(manifest["policy"]["external_pdf_days"], 7)
        self.assertEqual(manifest["policy"]["monthly_months"], 6)
        self.assertEqual(manifest["policy"]["monthly_scope"], "unconfirmed")
        self.assertTrue(manifest["policy"]["external_encryption_required"])
        self.assertFalse(manifest["status"]["external_verified"])
        self.assertEqual(b.restore_plan(bundle)["recovery_scope"]["monthly"], "unconfirmed")

    def test_policy_tamper_is_rejected(self):
        bundle = self.make_bundle()
        self.manifest(bundle, lambda m: m["policy"].update(external_pdf_days=30))
        with self.assertRaisesRegex(b.BackupError, "INVALID_POLICY"): b.verify(bundle)

    def test_streaming_read_is_bounded(self):
        path = self.root / "large"
        path.write_bytes(b"a" * (3 * 1024 * 1024 + 5))
        original = b.reader
        sizes = []
        @contextlib.contextmanager
        def guarded(p):
            with original(p) as stream:
                class Proxy:
                    def read(self, size=-1):
                        sizes.append(size)
                        if size < 0 or size > 1024 * 1024: raise AssertionError("unbounded read")
                        return stream.read(size)
                yield Proxy()
        with patch.object(b, "reader", guarded): result = b.file_info(path)
        self.assertEqual(result["sha256"], hashlib.sha256(path.read_bytes()).hexdigest())
        self.assertTrue(sizes)


    def request_cancel(self):
        b.CURRENT_CANCEL.get().request(signal.SIGTERM, None)

    def test_cancel_before_stop_preserves_initial_service(self):
        initial = self.control.services.initial_api
        def cancel(cfg):
            result = initial(cfg)
            self.request_cancel()
            return result
        with self.creation(), patch.object(self.control.services, "initial_api", side_effect=cancel), self.assertRaisesRegex(b.BackupError, "BACKUP_CANCELLED"):
            b.create(self.config, controller=self.control)
        self.assertNotIn("stop_api", self.control.services.events)
        self.assertNotIn("restart_api", self.control.services.events)
        self.assert_no_complete()

    def test_cancel_after_stop_recovers_owned_api(self):
        stop = self.control.services.request_api_stop
        def cancel(*args):
            receipt = stop(*args)
            self.request_cancel()
            return receipt
        with self.creation(), patch.object(self.control.services, "request_api_stop", side_effect=cancel), self.assertRaisesRegex(b.BackupError, "BACKUP_CANCELLED"):
            b.create(self.config, controller=self.control)
        self.assertTrue(self.control.services.running)
        _, state = self.failed_state()
        self.assertEqual(state["backup_error"], "BACKUP_CANCELLED")
        self.assertTrue(state["api_healthcheck_success"])
        self.assert_no_complete()

    def test_cancel_during_dump_recovers_api(self):
        def cancel(stage, **kwargs):
            self.request_cancel()
            pg.checkpoint()
        with self.creation(backup=cancel), self.assertRaisesRegex(b.BackupError, "BACKUP_CANCELLED"):
            b.create(self.config, controller=self.control)
        self.assertTrue(self.control.services.running)
        self.assert_no_complete()

    def test_cancel_during_pdf_copy_recovers_api(self):
        original = b.copy_document
        def cancel(*args):
            self.request_cancel()
            return original(*args)
        with self.creation(), patch.object(b, "copy_document", side_effect=cancel), self.assertRaisesRegex(b.BackupError, "BACKUP_CANCELLED"):
            b.create(self.config, controller=self.control)
        self.assertTrue(self.control.services.running)
        self.assert_no_complete()

    def test_additional_signals_do_not_interrupt_recovery(self):
        def extra():
            current = b.CURRENT_CANCEL.get()
            self.assertTrue(current.recovering)
            current.request(signal.SIGTERM, None)
            current.request(signal.SIGINT, None)
            current.checkpoint()
        self.control.services.on_restart = extra
        with self.creation(), self.assertRaisesRegex(b.BackupError, "BACKUP_CANCELLED"):
            b.create(self.config, controller=self.control)
        self.assertIn("health_api", self.control.services.events)
        self.assert_no_complete()

    def test_cancel_and_recovery_failure_remain_separate(self):
        self.control.services.restart_ok = False
        def cancel(stage, **kwargs):
            self.request_cancel()
            pg.checkpoint()
        with self.creation(backup=cancel), self.assertRaisesRegex(b.BackupError, "BACKUP_AND_RECOVERY_FAILED"):
            b.create(self.config, controller=self.control)
        _, state = self.failed_state()
        self.assertEqual(state["backup_error"], "BACKUP_CANCELLED")
        self.assertEqual(state["recovery_error"], "API_RESTART_FAILED")

    def test_original_signal_handlers_restored_after_failure_and_success(self):
        original = {n: signal.getsignal(n) for n in (signal.SIGTERM, signal.SIGINT)}
        self.make_bundle()
        self.assertEqual(original, {n: signal.getsignal(n) for n in original})
        with self.creation(backup=KeyboardInterrupt()), self.assertRaises(KeyboardInterrupt):
            b.create(self.config, controller=self.control)
        self.assertEqual(original, {n: signal.getsignal(n) for n in original})
        self.assertIsNone(pg.CHECKPOINT.get())
        self.assertIsNone(b.CURRENT_CANCEL.get())

    def test_recovery_receives_bounded_timeout(self):
        original = self.control.services.restart_api
        observed = []
        def bounded(*args, timeout):
            observed.append(timeout)
            return original(*args, timeout=timeout)
        with self.creation(), patch.object(self.control.services, "restart_api", side_effect=bounded):
            b.create(self.config, controller=self.control)
        self.assertEqual(len(observed), 1)
        self.assertGreater(observed[0], 0)
        self.assertLessEqual(observed[0], b.RECOVERY_SECONDS)

    @unittest.skipUnless(hasattr(signal, "setitimer"), "POSIX bounded recovery timer")
    def test_blocked_recovery_times_out_and_restores_alarm_handler(self):
        previous = signal.getsignal(signal.SIGALRM)
        def blocked(*args, timeout):
            time.sleep(5)
        with self.creation(), patch.object(b, "RECOVERY_SECONDS", 0.05), patch.object(self.control.services, "restart_api", side_effect=blocked), self.assertRaisesRegex(b.BackupError, "API_RECOVERY_TIMEOUT"):
            b.create(self.config, controller=self.control)
        self.assertEqual(signal.getsignal(signal.SIGALRM), previous)
        self.assertEqual(signal.getitimer(signal.ITIMER_REAL), (0.0, 0.0))
        _, state = self.failed_state()
        self.assertEqual(state["recovery_error"], "API_RECOVERY_TIMEOUT")
        self.assert_no_complete()

    @unittest.skipIf(os.name == "nt", "POSIX SIGTERM and process-group test")
    def test_real_sigterm_child_recovers_mock_api_and_restores_handlers(self):
        # Only a synthetic Python process; pg.command remains fail-closed/mocked.
        script = r"""
import importlib.util,sys,signal,time,os
from pathlib import Path
spec=importlib.util.spec_from_file_location('fixture', sys.argv[1])
t=importlib.util.module_from_spec(spec); spec.loader.exec_module(t)
case=t.BackupTests(); case.setUp()
def extra_signals():
    os.kill(os.getpid(),signal.SIGTERM); os.kill(os.getpid(),signal.SIGINT)
case.control.services.on_restart=extra_signals
old={n:signal.getsignal(n) for n in (signal.SIGTERM,signal.SIGINT)}
def wait(stage, **kwargs):
    print('STOPPED',flush=True)
    while True:
        t.pg.checkpoint(); time.sleep(.02)
try:
    with case.creation(backup=wait): t.b.create(case.config,controller=case.control)
except t.b.BackupError as error:
    assert str(error)=='BACKUP_CANCELLED'
    assert case.control.services.running
    assert 'health_api' in case.control.services.events
    assert old=={n:signal.getsignal(n) for n in old}
    case.assert_no_complete()
    print('RECOVERED',flush=True)
else: raise AssertionError('unexpected completion')
finally: case.doCleanups()
"""
        process = subprocess.Popen([sys.executable, "-B", "-c", script, str(Path(__file__).resolve())], stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        try:
            # Avoid an unbounded readline if the child fails before the checkpoint.
            import threading
            ready = []
            thread = threading.Thread(target=lambda: ready.append(process.stdout.readline()), daemon=True)
            thread.start(); thread.join(timeout=10)
            self.assertFalse(thread.is_alive(), "synthetic child readiness timeout")
            self.assertEqual(ready, ["STOPPED\n"])
            process.send_signal(signal.SIGTERM)
            output, errors = process.communicate(timeout=10)
            self.assertEqual(process.returncode, 0, errors)
            self.assertIn("RECOVERED", output)
        finally:
            if process.poll() is None: process.kill(); process.wait(timeout=5)

    def test_parent_sync_precedes_stop(self):
        original = b.sync_dir
        events = []
        stop = self.control.services.request_api_stop
        def sync(path):
            events.append(("sync", Path(path)))
            return original(path)
        def stopping(*args):
            self.assertIn(("sync", self.dest), events)
            self.assertIn(("sync", self.dest.parent), events)
            return stop(*args)
        with self.creation(), patch.object(b, "sync_dir", side_effect=sync), patch.object(self.control.services, "request_api_stop", side_effect=stopping):
            b.create(self.config, controller=self.control)

    def test_parent_sync_failure_prevents_stop(self):
        original = b.sync_dir
        def sync(path):
            if Path(path) == self.dest: raise OSError("synthetic sync failure")
            return original(path)
        with self.creation(), patch.object(b, "sync_dir", side_effect=sync), self.assertRaises(OSError):
            b.create(self.config, controller=self.control)
        self.assertNotIn("stop_api", self.control.services.events)

    def test_initial_journal_failure_prevents_stop(self):
        with self.creation(), patch.object(b.RunJournal, "update", side_effect=OSError("journal")), self.assertRaises(OSError):
            b.create(self.config, controller=self.control)
        self.assertNotIn("stop_api", self.control.services.events)

    def test_owner_marker_failure_prevents_stop(self):
        original = b.write_json
        def write(path, value):
            if path.name == ".owner.json": raise OSError("owner")
            return original(path, value)
        with self.creation(), patch.object(b, "write_json", side_effect=write), self.assertRaises(OSError):
            b.create(self.config, controller=self.control)
        self.assertNotIn("stop_api", self.control.services.events)

    def test_database_alias_is_rejected(self):
        alias = self.root / "db-alias"
        self.symlink(self.db, alias, target_is_directory=True)
        self.model["services"]["db"]["volumes"][0]["source"] = str(alias)
        with self.creation(), self.assertRaises(b.BackupError): b.create(self.config, controller=self.control)
        self.assertNotIn("stop_api", self.control.services.events)

    def test_database_overlap_same_parent_and_child_rejected(self):
        child = self.dest / "nested-db"
        child.mkdir(mode=0o700)
        for source in (self.dest, self.root, child):
            self.model["services"]["db"]["volumes"][0]["source"] = str(source)
            with self.subTest(source=source.name), self.creation(), self.assertRaisesRegex(b.BackupError, "OVERLAPS_DATABASE"):
                b.create(self.config, controller=self.control)
        self.assertNotIn("stop_api", self.control.services.events)

    def test_database_path_unverifiable_fails_closed(self):
        self.model["services"]["db"]["volumes"][0]["source"] = str(self.root / "absent")
        with self.creation(), self.assertRaisesRegex(b.BackupError, "DATABASE_PATH_UNVERIFIED"):
            b.create(self.config, controller=self.control)
        self.assertNotIn("stop_api", self.control.services.events)

    def test_database_path_normalized_like_mount_comparison(self):
        self.assertEqual(b.database_path(str(self.db)), self.db.resolve(strict=True))
        self.assertTrue(b.verify(self.make_bundle())["integrity_verified"])

    def publication_sync_failure(self, *, fail_receipt_sync=False, fail_record=False):
        original = b.sync_dir
        problem = OSError("first publication sync error")
        def sync(path):
            finals = [p for p in self.dest.iterdir() if b.ID.fullmatch(p.name)]
            if Path(path) == self.dest and finals:
                if not fail_receipt_sync or (finals[0] / "publication.json").exists():
                    raise problem
            return original(path)
        write = b.write_json
        def failing_record(path, value):
            if fail_record and path.name == "failure.json": raise OSError("secondary error")
            return write(path, value)
        with self.creation(), patch.object(b, "sync_dir", side_effect=sync), patch.object(b, "write_json", side_effect=failing_record), self.assertRaises(OSError) as caught:
            b.create(self.config, controller=self.control)
        self.assertIs(caught.exception, problem)
        final = next(p for p in self.dest.iterdir() if b.ID.fullmatch(p.name))
        self.assertTrue((final / "publication-pending.json").is_file())
        self.assertEqual(list(self.dest.glob(".*.incomplete")), [])
        for command in (b.verify, b.restore_plan):
            with self.assertRaisesRegex(b.BackupError, "PUBLICATION_UNCONFIRMED"): command(final)
        return final

    def test_rename_success_then_root_sync_failure_is_unconfirmed(self):
        final = self.publication_sync_failure()
        self.assertTrue((final / "failure.json").is_file())
        state = b.read_json(final / "run-state.json")
        self.assertEqual(state["phase"], "failed")

    def test_publication_failure_record_error_preserves_first_error(self):
        self.publication_sync_failure(fail_record=True)

    def test_receipt_sync_failure_keeps_pending_marker(self):
        self.publication_sync_failure(fail_receipt_sync=True)

    def test_rename_failure_keeps_incomplete_and_first_error(self):
        problem = OSError("rename failed")
        original = b.os.rename
        original_path = Path.rename
        def rename(src, dst, **kwargs):
            if str(src).endswith(".incomplete"): raise problem
            return original(src, dst, **kwargs)
        def path_rename(src, dst):
            if src.name.endswith(".incomplete"): raise problem
            return original_path(src, dst)
        with self.creation(), patch.object(b.os, "rename", side_effect=rename), patch.object(Path, "rename", path_rename), self.assertRaises(OSError) as caught:
            b.create(self.config, controller=self.control)
        self.assertIs(caught.exception, problem)
        self.assert_no_complete()

    def test_complete_manifest_without_publication_receipt_is_not_verified(self):
        bundle = self.make_bundle()
        (bundle / "publication.json").unlink()
        for command in (b.verify, b.restore_plan):
            with self.assertRaises((b.BackupError, OSError)): command(bundle)

    def test_publication_failure_preserves_existing_normal_bundle(self):
        bundle = self.make_bundle()
        digest = b.file_info(bundle / "manifest.json")
        original = b.write_json
        def failed(path, value):
            if path.name == "publication.json": raise OSError("new receipt failed")
            return original(path, value)
        with self.creation(), patch.object(b, "write_json", side_effect=failed), self.assertRaises(OSError):
            b.create(self.config, controller=self.control)
        self.assertEqual(b.file_info(bundle / "manifest.json"), digest)
        self.assertTrue(b.verify(bundle)["integrity_verified"])

    @unittest.skipIf(os.name == "nt", "POSIX owner/mode contract; Windows ACL remains unverified")
    def test_untrusted_backup_root_mode_and_owner_rejected(self):
        self.dest.chmod(0o777)
        with self.creation(), self.assertRaisesRegex(b.BackupError, "UNSAFE_BACKUP_PERMISSIONS"):
            b.create(self.config, controller=self.control)
        self.dest.chmod(0o700)
        real = os.getuid()
        with patch.object(b.os, "getuid", return_value=real+100000), self.assertRaisesRegex(b.BackupError, "UNTRUSTED_BACKUP_OWNER"):
            b.RootGuard(self.dest)
        self.assertNotIn("stop_api", self.control.services.events)

    def test_parent_replacement_detected_after_initial_check(self):
        guard = b.RootGuard(self.dest)
        previous = self.root / "old-backup"
        self.dest.rename(previous)
        self.dest.mkdir(mode=0o700)
        with self.assertRaisesRegex(b.BackupError, "BACKUP_PATH_CHANGED"): guard.check()
        self.assertEqual(list(self.dest.iterdir()), [])

    def test_parent_symlink_replacement_detected(self):
        guard = b.RootGuard(self.dest)
        previous = self.root / "old-backup"
        self.dest.rename(previous)
        self.symlink(previous, self.dest, target_is_directory=True)
        with self.assertRaises(b.BackupError): guard.check()

    @unittest.skipIf(os.name == "nt", "POSIX open lock replacement; Windows denies rename of open file")
    def test_lock_inode_replacement_detected_and_foreign_lock_retained(self):
        with b.BundleLock(self.dest) as lock:
            old = self.dest / "old-lock"
            lock.path.rename(old)
            lock.path.write_bytes(b"foreign")
            with self.assertRaisesRegex(b.BackupError, "LOCK_REPLACED"): lock.check()
        self.assertEqual((self.dest / ".f19.lock").read_bytes(), b"foreign")
        self.assertTrue(old.is_file())

    @unittest.skipIf(os.name == "nt", "POSIX dir_fd identity race test")
    def test_parent_fd_replacement_does_not_redirect_file_write(self):
        old = self.root / "old-backup"
        original = b.pg.os.open
        triggered = False
        def opening(path, flags, *args, **kwargs):
            nonlocal triggered
            if path == "entry" and flags & os.O_CREAT and not triggered:
                triggered = True
                self.dest.rename(old)
                self.dest.mkdir(mode=0o700)
            return original(path, flags, *args, **kwargs)
        with patch.object(pg.os, "open", side_effect=opening), self.assertRaises(ValueError):
            with pg.exclusive_file(self.dest / "entry") as stream: stream.write(b"owned")
        self.assertFalse((self.dest / "entry").exists())
        self.assertEqual((old / "entry").read_bytes(), b"owned")

    def journal_write_fault(self, kind):
        journal = self.dest / "run-state.json"
        b.write_json(journal, {"version": "old"})
        foreign = self.dest / ".run-state.json.foreign.next"
        foreign.write_bytes(b"foreign")
        original = pg.exclusive_file
        @contextlib.contextmanager
        def partial(path):
            with original(path) as stream:
                class Partial:
                    def fileno(self): return stream.fileno()
                    def flush(self): return stream.flush()
                    def write(self, data):
                        stream.write(data[:3]); stream.flush()
                        raise OSError("partial write")
                yield Partial()
        if kind == "write":
            with patch.object(pg, "exclusive_file", partial), self.assertRaises(OSError):
                b.replace_owned_json(self.dest, "run-state.json", {"version": "failed"})
        else:
            with patch.object(b.os, "fsync", side_effect=OSError("fsync failed")), self.assertRaises(OSError):
                b.replace_owned_json(self.dest, "run-state.json", {"version": "failed"})
        self.assertEqual(b.read_json(journal), {"version": "old"})
        self.assertEqual(foreign.read_bytes(), b"foreign")
        self.assertEqual(list(self.dest.glob("*.next")), [foreign])
        b.replace_owned_json(self.dest, "run-state.json", {"version": "recovered"})
        self.assertEqual(b.read_json(journal), {"version": "recovered"})

    def test_partial_journal_write_preserves_old_and_allows_later_update(self):
        self.journal_write_fault("write")

    def test_journal_fsync_failure_preserves_old_and_allows_later_update(self):
        self.journal_write_fault("fsync")

    def test_journal_failure_during_stop_still_records_later_recovery(self):
        original = b.replace_owned_json
        failed = False
        def once(stage, name, value):
            nonlocal failed
            if name == "run-state.json" and value.get("stop_owned") and not failed:
                failed = True
                raise OSError("one write failed")
            return original(stage, name, value)
        with self.creation(), patch.object(b, "replace_owned_json", side_effect=once), self.assertRaises(OSError):
            b.create(self.config, controller=self.control)
        _, state = self.failed_state()
        self.assertTrue(state["api_healthcheck_success"])
        self.assertTrue(self.control.services.running)



    def test_lock_open_parent_error_closes_only_new_handle(self):
        original = pg.parent_handle
        @contextlib.contextmanager
        def changed(path):
            with original(path) as handle:
                yield handle
            raise ValueError("parent changed")
        real_close = os.close
        closed = []
        def close(fd):
            closed.append(fd)
            return real_close(fd)
        with patch.object(pg, "parent_handle", changed), patch.object(os, "close", side_effect=close), self.assertRaises(ValueError):
            with b.BundleLock(self.dest): pass
        self.assertTrue(closed)
        # The lock file is retained and can still be acquired by a later run.
        self.assertTrue((self.dest / ".f19.lock").is_file())
        with b.BundleLock(self.dest): pass



class ManifestSnapshotTests(unittest.TestCase):
    # Reuse the existing synthetic producer, not a hand-crafted success manifest.
    setUp = BackupTests.setUp
    save_config = BackupTests.save_config
    fake_backup = BackupTests.fake_backup
    fake_finalize = BackupTests.fake_finalize
    creation = BackupTests.creation
    make_bundle = BackupTests.make_bundle

    def rewrite_receipt(self, bundle, raw):
        receipt = json.loads((bundle / "publication.json").read_bytes())
        receipt["manifest_sha256"] = hashlib.sha256(raw).hexdigest()
        (bundle / "publication.json").write_text(json.dumps(receipt), encoding="utf-8")
        return receipt

    @contextlib.contextmanager
    def during_payload(self, bundle, action):
        info, fired = b.file_info, []
        def changed(path):
            if path == bundle / "database.dump" and not fired:
                fired.append(True)
                action()
            return info(path)
        with patch.object(b, "file_info", side_effect=changed):
            yield
        self.assertTrue(fired)

    def test_manifest_snapshot_normal_hash(self):
        bundle = self.make_bundle()
        raw = (bundle / "manifest.json").read_bytes()
        self.assertEqual(b.verify(bundle)["manifest_sha256"], hashlib.sha256(raw).hexdigest())

    def test_manifest_snapshot_raw_whitespace_order_hash(self):
        bundle = self.make_bundle()
        manifest = json.loads((bundle / "manifest.json").read_bytes())
        raw = (" \n" + json.dumps(dict(reversed(list(manifest.items()))), indent=3) + "\n \t").encode()
        (bundle / "manifest.json").write_bytes(raw)
        self.rewrite_receipt(bundle, raw)
        self.assertNotEqual(hashlib.sha256(raw).hexdigest(),
                            hashlib.sha256(json.dumps(manifest, sort_keys=True).encode()).hexdigest())
        self.assertEqual(b.verify(bundle)["manifest_sha256"], hashlib.sha256(raw).hexdigest())

    def test_manifest_snapshot_same_length_mutation_with_matching_receipt_rejected(self):
        bundle = self.make_bundle()
        path = bundle / "manifest.json"
        original = path.read_bytes()
        changed = original.replace(b"f19-bundle-v1", b"f19-bundle-v9", 1)
        self.assertEqual(len(original), len(changed))
        self.assertNotEqual(hashlib.sha256(original).digest(), hashlib.sha256(changed).digest())
        # A receipt for B is already on disk, while A is still parsed first.
        self.rewrite_receipt(bundle, changed)
        with self.during_payload(bundle, lambda: path.write_bytes(changed)):
            with self.assertRaises(b.BackupError):
                b.verify(bundle)

    def test_manifest_snapshot_replacement_rejected(self):
        bundle = self.make_bundle()
        path = bundle / "manifest.json"
        replacement = self.root / "replacement"
        replacement.write_bytes(path.read_bytes())
        with self.during_payload(bundle, lambda: os.replace(replacement, path)):
            with self.assertRaisesRegex(b.BackupError, "FILE_CHANGED"):
                b.verify(bundle)

    def test_manifest_snapshot_removed_rejected(self):
        bundle = self.make_bundle()
        with self.during_payload(bundle, (bundle / "manifest.json").unlink):
            with self.assertRaises((b.BackupError, OSError)):
                b.verify(bundle)

    def test_manifest_snapshot_permission_failure_rejected(self):
        bundle = self.make_bundle()
        original = b.reader
        denied = []
        @contextlib.contextmanager
        def guarded(path):
            if path == bundle / "manifest.json" and denied:
                raise PermissionError("synthetic permission failure")
            with original(path) as stream:
                yield stream
        with patch.object(b, "reader", guarded), self.during_payload(bundle, lambda: denied.append(True)):
            with self.assertRaises(PermissionError):
                b.verify(bundle)

    def test_manifest_snapshot_mutation_before_return_rejected(self):
        bundle = self.make_bundle()
        path = bundle / "manifest.json"
        original = b.read_json
        def changed(p):
            result = original(p)
            if p == bundle / "database-metadata.json":
                path.write_bytes(path.read_bytes() + b" ")
            return result
        with patch.object(b, "read_json", side_effect=changed), self.assertRaises(b.BackupError):
            b.verify(bundle)

    def test_manifest_snapshot_final_hash_race_rejected(self):
        bundle = self.make_bundle()
        path = bundle / "manifest.json"
        original = b.file_info
        raw = path.read_bytes()
        fired = []
        def raced(p):
            value = original(p)
            if p == path and not fired:
                fired.append(True)
                path.write_bytes(raw.replace(b"f19-bundle-v1", b"f19-bundle-v9", 1))
            return value
        with patch.object(b, "file_info", side_effect=raced):
            # No second pathname hash may supply a successful return value.
            result = b.verify(bundle)
        self.assertEqual(result["manifest_sha256"], hashlib.sha256(raw).hexdigest())

    def test_manifest_snapshot_mtime_restored_change_rejected(self):
        bundle = self.make_bundle()
        path = bundle / "manifest.json"
        before = path.stat()
        raw = path.read_bytes().replace(b"f19-bundle-v1", b"f19-bundle-v9", 1)
        def change():
            path.write_bytes(raw)
            os.utime(path, ns=(before.st_atime_ns, before.st_mtime_ns))
        self.rewrite_receipt(bundle, raw)
        with self.during_payload(bundle, change), self.assertRaises(b.BackupError):
            b.verify(bundle)

    def test_manifest_snapshot_size_limit(self):
        bundle = self.make_bundle()
        (bundle / "manifest.json").write_bytes(b" " * (16 * 1024 * 1024 + 1))
        with self.assertRaisesRegex(b.BackupError, "JSON_TOO_LARGE"):
            b.verify(bundle)

    def test_manifest_snapshot_bad_json(self):
        bundle = self.make_bundle()
        (bundle / "manifest.json").write_bytes(b'{"incomplete":')
        with self.assertRaises(ValueError):
            b.verify(bundle)

    def test_manifest_snapshot_bad_utf8(self):
        bundle = self.make_bundle()
        (bundle / "manifest.json").write_bytes(b'{"bad":"\xff"}')
        with self.assertRaises(UnicodeError):
            b.verify(bundle)

    def test_manifest_snapshot_duplicate_keys(self):
        bundle = self.make_bundle()
        (bundle / "manifest.json").write_bytes(b'{"format":1,"format":2}')
        with self.assertRaisesRegex(b.BackupError, "DUPLICATE_JSON_KEY"):
            b.verify(bundle)

    def test_manifest_snapshot_read_growth_is_bounded(self):
        bundle = self.make_bundle()
        original = b.reader
        requests = []
        class Growing:
            def fileno(self): return self.stream.fileno()
            def read(self, size=-1):
                requests.append(size)
                if size < 0:
                    raise AssertionError("Unbounded manifest read")
                return b" " * size
        @contextlib.contextmanager
        def growth(path):
            with original(path) as stream:
                if path.name == "manifest.json":
                    wrapper = Growing()
                    wrapper.stream = stream
                    yield wrapper
                else:
                    yield stream
        with patch.object(b, "reader", growth), self.assertRaisesRegex(b.BackupError, "JSON_TOO_LARGE"):
            b.verify(bundle)
        self.assertTrue(requests)
        self.assertTrue(all(0 < n <= 1024 * 1024 for n in requests))
        self.assertLessEqual(sum(requests), 16 * 1024 * 1024 + 1)

    def test_manifest_snapshot_change_during_read(self):
        bundle = self.make_bundle()
        path = bundle / "manifest.json"
        original = b.pg.open_regular
        class Changing:
            def __init__(self, stream): self.stream = stream; self.changed = False
            def __getattr__(self, name): return getattr(self.stream, name)
            def read(self, size=-1):
                raw = self.stream.read(size)
                if not self.changed:
                    self.changed = True
                    with path.open("ab") as writer:
                        writer.write(b" ")
                return raw
        @contextlib.contextmanager
        def changed(p, *args, **kwargs):
            with original(p, *args, **kwargs) as stream:
                yield Changing(stream) if p == path else stream
        with patch.object(b.pg, "open_regular", changed), self.assertRaises((b.BackupError, ValueError)):
            b.verify(bundle)

    def test_manifest_snapshot_db_failure_blocks_hash(self):
        bundle = self.make_bundle()
        (bundle / "database.dump").write_bytes(b"corrupt")
        with self.assertRaisesRegex(b.BackupError, "CHECKSUM_MISMATCH"):
            b.verify(bundle)

    def test_manifest_snapshot_pdf_failure_blocks_restore_plan(self):
        bundle = self.make_bundle()
        (bundle / "documents" / NAME).write_bytes(b"corrupt")
        with self.assertRaisesRegex(b.BackupError, "CHECKSUM_MISMATCH"):
            b.restore_plan(bundle)

    def test_manifest_snapshot_changed_manifest_blocks_restore_plan(self):
        bundle = self.make_bundle()
        path = bundle / "manifest.json"
        raw = path.read_bytes().replace(b"f19-bundle-v1", b"f19-bundle-v9", 1)
        self.rewrite_receipt(bundle, raw)
        with self.during_payload(bundle, lambda: path.write_bytes(raw)):
            with self.assertRaises(b.BackupError):
                b.restore_plan(bundle)

    def test_manifest_snapshot_read_checkpoint_cancellation(self):
        bundle = self.make_bundle()
        with patch.object(pg, "checkpoint", side_effect=b.BackupError("SYNTHETIC_CANCEL")):
            with self.assertRaisesRegex(b.BackupError, "SYNTHETIC_CANCEL"):
                b.verify(bundle)


class VerificationSnapshotAPITests(unittest.TestCase):
    setUp = BackupTests.setUp
    save_config = BackupTests.save_config
    fake_backup = BackupTests.fake_backup
    fake_finalize = BackupTests.fake_finalize
    creation = BackupTests.creation
    make_bundle = BackupTests.make_bundle

    def test_internal_snapshot_raw_hash_and_identity(self):
        bundle = self.make_bundle()
        raw = (bundle / "manifest.json").read_bytes()
        snapshot = b._verified_manifest(bundle)
        self.assertEqual(snapshot.raw_bytes, raw)
        self.assertEqual(snapshot.sha256, hashlib.sha256(raw).hexdigest())
        self.assertEqual(snapshot.backup_id, bundle.name)

    def test_internal_snapshot_is_immutable(self):
        snapshot = b._verified_manifest(self.make_bundle())
        with self.assertRaises(AttributeError):
            snapshot.sha256 = "0" * 64
        with self.assertRaises(TypeError):
            snapshot.raw_bytes[0] = 0

    def test_snapshot_parsed_objects_are_independent(self):
        snapshot = b._verified_manifest(self.make_bundle())
        first = b.parse_json(snapshot.raw_bytes)
        first["documents"].clear()
        first["database"]["sha256"] = "0" * 64
        second = b.parse_json(snapshot.raw_bytes)
        self.assertTrue(second["documents"])
        self.assertNotEqual(second["database"]["sha256"], "0" * 64)
        self.assertEqual(snapshot.sha256, hashlib.sha256(snapshot.raw_bytes).hexdigest())

    def test_public_verify_schema_and_no_snapshot_leak(self):
        bundle = self.make_bundle()
        expected = {"backup_id": bundle.name, "integrity_verified": True,
                    "consistency_evidence_recorded": True, "external_verified": False,
                    "restore_verified": False,
                    "manifest_sha256": hashlib.sha256((bundle / "manifest.json").read_bytes()).hexdigest()}
        result = b.verify(bundle)
        self.assertEqual(result, expected)
        result["manifest_sha256"] = "0" * 64
        self.assertEqual(b.verify(bundle), expected)

    def test_cli_verify_only_public_summary(self):
        bundle = self.make_bundle()
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code = b.main(["verify", str(bundle)])
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(output.getvalue()), b.verify(bundle))
        self.assertNotIn("documents", output.getvalue())
        self.assertNotIn("raw_bytes", output.getvalue())


class PostgresSelectionTests(unittest.TestCase):
    def test_legacy_cli_signature_is_preserved(self):
        with patch.object(sys, "argv", ["postgres.py", "backup"]), patch.object(pg, "backup", return_value=(Path("fake"), {})) as backup:
            pg.main()
        backup.assert_called_once_with(pg.ROOT / "infra/runtime/backups")

    def test_partial_explicit_selection_is_rejected(self):
        with patch.object(sys, "argv", ["postgres.py", "backup", "--project-name", "isolated"]), contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            pg.main()

    def test_legacy_verify_cli(self):
        with patch.object(sys, "argv", ["postgres.py", "verify", "fake.dump"]), patch.object(pg, "verify") as verify:
            pg.main()
        verify.assert_called_once_with(Path("fake.dump"), pg.ROOT / "infra/runtime/restore-tests")

    def test_explicit_cli_target_and_env_isolation(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder).resolve() / "input"
            path.write_text("", encoding="utf-8")
            with patch.dict(os.environ, {"POSTGRES_PASSWORD": "ambient-poison", "COMPOSE_FILE": "wrong"}), patch.object(sys, "argv", ["postgres.py", "backup", "--compose-file", str(path), "--project-name", "isolated", "--env-file", str(path)]), patch.object(pg, "backup", return_value=(Path("fake"), {})) as backup:
                pg.main()
            target = backup.call_args.kwargs["target"]
            self.assertEqual(target.project, "isolated")
            self.assertNotIn("POSTGRES_PASSWORD", target.env)
            self.assertNotIn("COMPOSE_FILE", target.env)
            self.assertIn("--env-file", target.args)

    def test_existing_dump_pipeline_reuses_explicit_target_without_starting_db(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder).resolve()
            (root / "PG_VERSION").write_text("17", encoding="utf-8")
            env_file = root / "env"
            env_file.write_text("", encoding="utf-8")
            target = pg.ComposeTarget([env_file], "selected", env_file)
            model = {"services": {"db": {"image": "postgres:17", "environment": {"POSTGRES_PASSWORD": "synthetic"},
                     "volumes": [{"target": "/var/lib/postgresql/data", "source": str(root)}]}}}
            calls = []
            def command(args, **kwargs):
                calls.append(args)
                self.assertEqual(kwargs.get("env"), target.env)
                if "ps" in args: return b"source-id"
                if "printenv" in args: return b"testdb"
                if kwargs.get("output_file") is not None:
                    kwargs["output_file"].write(b"PGDMP synthetic")
                    if kwargs.get("stream_hash"):
                        return {"sha256": hashlib.sha256(b"PGDMP synthetic").hexdigest(), "bytes": len(b"PGDMP synthetic")}
                    return b""
                if "--list" in args: return b";archive\n1; entry\n"
                raise AssertionError(args)
            with patch.object(target, "model", return_value=model), patch.object(target, "validate_container") as check, \
                    patch.object(pg, "inspect_container", return_value={"container_id": "source-id"}), \
                    patch.object(pg, "command", side_effect=command), \
                    patch.object(pg, "fingerprints", return_value={"schema_sha256": "a" * 64, "data_sha256": "b" * 64}):
                archive, metadata = pg.backup(root / "output", target=target, quiet=True)
            self.assertEqual(check.call_count, 2)
            check.assert_called_with("source-id", model)
            self.assertEqual(metadata["archive_sha256"], pg.sha256(archive))
            self.assertEqual(metadata["archive_entries"], 1)
            self.assertTrue(Path(str(archive) + ".json").is_file())
            self.assertFalse(any(x in call for call in calls for x in ("up", "stop", "down")))
            self.assertTrue(any("pg_dump" in " ".join(call) for call in calls))

    def test_deferred_dump_has_no_full_hash_or_fingerprint_until_finalization(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder).resolve()
            (root / "PG_VERSION").write_text("17", encoding="utf-8")
            env_file = root / "env"
            env_file.write_text("", encoding="utf-8")
            target = pg.ComposeTarget([env_file], "selected", env_file)
            model = {"services": {"db": {"image": "postgres:17", "environment": {"POSTGRES_PASSWORD": "synthetic"},
                     "volumes": [{"target": "/var/lib/postgresql/data", "source": str(root)}]}}}
            def command(args, **kwargs):
                if "ps" in args: return b"source-id"
                if "printenv" in args: return b"testdb"
                if kwargs.get("output_file") is not None:
                    kwargs["output_file"].write(b"PGDMP synthetic")
                    if kwargs.get("stream_hash"):
                        return {"sha256": hashlib.sha256(b"PGDMP synthetic").hexdigest(), "bytes": len(b"PGDMP synthetic")}
                    return b""
                if "--list" in args: return b";archive\n1; entry\n"
                raise AssertionError(args)
            with patch.object(target, "model", return_value=model), patch.object(target, "validate_container"), \
                    patch.object(pg, "inspect_container", return_value={"container_id": "source-id"}), \
                    patch.object(pg, "command", side_effect=command):
                with patch.object(pg, "sha256", side_effect=AssertionError("hash before recovery")), \
                        patch.object(pg, "fingerprints", side_effect=AssertionError("fingerprint before recovery")):
                    archive, metadata = pg.backup(root / "output", target=target, quiet=True, defer_validation=True)
                self.assertIsNone(metadata["archive_sha256"])
                self.assertTrue(metadata["validation_deferred"])
                with patch.object(pg, "fingerprints", return_value={"schema_sha256": "a" * 64, "data_sha256": "b" * 64}):
                    result = pg.finalize_backup(archive, metadata, target=target)
                self.assertEqual(result["archive_sha256"], pg.sha256(archive))
                self.assertNotIn("validation_deferred", result)
                self.assertEqual(json.loads(Path(str(archive) + ".json").read_text(encoding="utf-8")), result)

    def test_explicit_backup_failure_does_not_expose_other_service_secrets(self):
        with patch.object(pg, "_backup", side_effect=RuntimeError("private webhook credential")):
            with self.assertRaises(RuntimeError) as error:
                pg.backup(Path("unused"), target=object())
        self.assertNotIn("credential", str(error.exception))
        self.assertNotIn("webhook", str(error.exception))

    def test_model_project_mismatch(self):
        with tempfile.TemporaryDirectory() as folder:
            p = Path(folder).resolve() / "file"
            p.write_text("", encoding="utf-8")
            t = pg.ComposeTarget([p], "expected", p)
            with patch.object(pg, "command", side_effect=[b"", b'{"name":"wrong"}']), self.assertRaisesRegex(RuntimeError, "project mismatch"):
                t.model()

    def test_container_label_environment_mount_and_image_validation(self):
        with tempfile.TemporaryDirectory() as folder:
            p = Path(folder).resolve() / "file"
            p.write_text("", encoding="utf-8")
            t = pg.ComposeTarget([p], "expected", p)
            expected = {"image": "postgres:17", "environment": {"POSTGRES_DB": "db", "POSTGRES_USER": "user", "POSTGRES_PASSWORD": "not-real"}, "volumes": [{"type": "bind", "source": folder, "target": "/var/lib/postgresql/data"}]}
            item = {"Config": {"Labels": {"com.docker.compose.project": "expected", "com.docker.compose.service": "db"}, "Image": "postgres:17", "Env": [k + "=" + v for k, v in expected["environment"].items()]}, "Mounts": [{"Destination": "/var/lib/postgresql/data", "Source": folder, "Type": "bind"}]}
            model = {"services": {"db": expected}}
            with patch.object(pg, "command", return_value=json.dumps([item]).encode()): t.validate_container("id", model)
            for field in ("project", "service", "environment", "mount", "image"):
                wrong = copy.deepcopy(item)
                if field in ("project", "service"): wrong["Config"]["Labels"]["com.docker.compose." + field] = "wrong"
                elif field == "environment": wrong["Config"]["Env"] = []
                elif field == "mount": wrong["Mounts"] = []
                else: wrong["Config"]["Image"] = "wrong"
                with self.subTest(field=field), patch.object(pg, "command", return_value=json.dumps([wrong]).encode()), self.assertRaises(RuntimeError): t.validate_container("id", model)


    def test_real_deferred_finalize_detects_same_size_capture_tamper(self):
        with tempfile.TemporaryDirectory() as folder:
            archive = Path(folder) / "capture.dump"
            original = b"PGDMP synthetic"
            archive.write_bytes(original)
            metadata = {"validation_deferred": True, "capture_sha256": hashlib.sha256(original).hexdigest(),
                        "capture_bytes": len(original), "archive_bytes": len(original)}
            pg.write_json(Path(str(archive) + ".json"), metadata)
            archive.write_bytes(b"X" + original[1:])
            with patch.object(pg, "command") as command, self.assertRaisesRegex(RuntimeError, "checksum mismatch"):
                pg.finalize_backup(archive, metadata, target=object())
            command.assert_not_called()
            self.assertEqual(json.loads(Path(str(archive) + ".json").read_text(encoding="utf-8")), metadata)

    def test_deferred_finalize_requires_capture_baseline(self):
        with tempfile.TemporaryDirectory() as folder:
            archive = Path(folder) / "capture.dump"
            archive.write_bytes(b"PGDMP synthetic")
            metadata = {"validation_deferred": True}
            pg.write_json(Path(str(archive) + ".json"), metadata)
            with patch.object(pg, "command") as command, self.assertRaisesRegex(RuntimeError, "checksum mismatch"):
                pg.finalize_backup(archive, metadata, target=object())
            command.assert_not_called()

    def test_streamed_child_output_hashes_exact_written_bytes(self):
        # Synthetic Python producer only; no PostgreSQL executable is called.
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "synthetic.dump"
            sizes = []
            with pg.exclusive_file(path) as output:
                class Bounded:
                    def write(self, block):
                        sizes.append(len(block))
                        self_check.assertLessEqual(len(block), 1024 * 1024)
                        return output.write(block)
                self_check = self
                result = pg.command([sys.executable, "-B", "-c", "import sys;sys.stdout.buffer.write(b'x'*(3*1024*1024+17))"], output_file=Bounded(), stream_hash=True)
            self.assertEqual(result["sha256"], pg.sha256(path))
            self.assertEqual(result["bytes"], path.stat().st_size)
            self.assertGreater(len(sizes), 1)

    @unittest.skipIf(os.name == "nt", "POSIX process-group cancellation")
    def test_cancel_reaps_owned_python_process_group_before_return(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "writes"
            child = "import sys,time; f=open(sys.argv[1],'ab',buffering=0)\nwhile True: f.write(b'x');time.sleep(.02)"
            parent = "import subprocess,sys,time;subprocess.Popen([sys.executable,'-B','-c',sys.argv[1],sys.argv[2]]);time.sleep(20)"
            def cancel():
                if path.exists() and path.stat().st_size > 2: b.fail("BACKUP_CANCELLED")
            with pg.execution(cancel), self.assertRaisesRegex(b.BackupError, "BACKUP_CANCELLED"):
                pg.command([sys.executable, "-B", "-c", parent, child, str(path)], timeout=10)
            observed = path.stat().st_size
            time.sleep(.15)
            self.assertEqual(path.stat().st_size, observed)

    @unittest.skipIf(os.name == "nt", "POSIX controlled process timeout")
    def test_owned_child_timeout_is_bounded(self):
        start = time.monotonic()
        with pg.execution(lambda: None), self.assertRaises(subprocess.TimeoutExpired):
            pg.command([sys.executable, "-B", "-c", "import time;time.sleep(20)"], timeout=.1)
        self.assertLess(time.monotonic()-start, 5)

    @unittest.skipUnless(os.name == "nt", "Windows controlled process fail-closed contract")
    def test_windows_controlled_child_launch_is_blocked_without_tree_contract(self):
        with pg.execution(lambda: None), patch.object(pg.subprocess, "Popen") as launch, self.assertRaisesRegex(RuntimeError, "POSIX"):
            pg.command([sys.executable, "-B", "-c", "pass"])
        launch.assert_not_called()



    def test_native_file_access_uses_real_platform_when_os_name_is_mocked(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "native-file"
            opposite = "posix" if os.name == "nt" else "nt"
            with patch.object(pg.os, "name", opposite):
                with pg.exclusive_file(path) as stream: stream.write(b"native")
                with pg.open_regular(path) as stream: self.assertEqual(stream.read(), b"native")



if __name__ == "__main__":
    unittest.main()

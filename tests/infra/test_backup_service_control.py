"""Synthetic service evidence tests; no Docker, DB, HTTP or runtime transport."""
import contextlib
import copy
import importlib.util
import io
import json
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("service_control", Path(__file__).resolve().parents[2] / "ops/backup_service_control.py")
s = importlib.util.module_from_spec(spec)
spec.loader.exec_module(s)
b = s.b
RUN = "20261125T023000Z_" + "b" * 32
CFG = {"scope": "synthetic_only"}


class MemoryJournal:
    def __init__(self):
        self.data = b.execution_state(RUN)
        self.persistence_failed = False

    def update(self, **values):
        changed = {**self.data, **values}
        b.validate_execution(changed)
        self.data = changed

    def safe_update(self, **values):
        try:
            self.update(**values)
        except BaseException:
            self.persistence_failed = True


class ServiceTests(unittest.TestCase):
    def setUp(self):
        self.runtime = s.SyntheticRuntime()
        self.journal = MemoryJournal()
        self.controller = s.synthetic_controller(self.runtime)
        self.adapter = self.controller.services
        self.error = None

    @contextlib.contextmanager
    def window(self):
        def intent(journal):
            journal.update(phase="stop_requested", stop_intent=True)
        with patch.object(b, "durable_stop_intent", side_effect=intent), \
                patch.object(b.pg, "command", side_effect=AssertionError("external command")), \
                b.Cancellation() as cancellation, b.pg.execution(cancellation.checkpoint):
            with self.controller.window(CFG, journal=self.journal) as lease:
                yield lease

    def execute(self, *, callback=None, database=True, documents=True):
        try:
            with self.window() as lease:
                if callback:
                    callback(lease)
                self.adapter.capture_result(database=database, documents=documents)
        except BaseException as error:
            self.error = error
        return self.adapter.result(primary_error=self.journal.data["backup_error"],
                                   recovery_error=self.journal.data["recovery_error"])

    def assertBlocked(self, **kwargs):
        result = self.execute(**kwargs)
        self.assertIsNotNone(self.error)
        self.assertFalse(result["simulated_success"])
        self.assertFalse(result["publication_authorized"])
        return result

    def test_success_uses_existing_controller_and_order(self):
        self.assertIsInstance(self.controller, b.APIStopController)
        self.assertIs(s.SyntheticController.__bases__[0], b.APIStopController)
        result = self.execute()
        self.assertIsNone(self.error)
        self.assertTrue(result["simulated_success"])
        self.assertEqual(self.runtime.events, ["preflight", "stop", "drain", "capture", "restart", "health"])
        self.assertEqual(result["transitions"], ["preflight_checked", "stop_requested", "drain_pending",
                         "drain_verified", "backup_in_progress", "restart_required", "restart_requested",
                         "health_pending", "service_recovered"])
        self.assertTrue(self.journal.data["api_restart_success"])
        self.assertTrue(self.journal.data["api_healthcheck_success"])
        self.assertEqual(self.runtime.db["state"], "running")
        self.assertFalse(result["consistency_verified"])
        self.assertFalse(result["operational_evidence_verified"])

    def test_downtime_measured_separately(self):
        self.runtime.durations.update(stop=1, drain=2, capture=3, restart=1, health=1)
        self.execute()
        self.assertEqual(self.journal.data["api_downtime_seconds"], 8)
        self.assertEqual(self.runtime.events[-2:], ["restart", "health"])

    def test_already_stopped_no_restart(self):
        self.runtime.api.update(state="exited", healthy=False, finished=3)
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)
        self.assertNotIn("restart", self.runtime.events)

    def test_unhealthy_initial_no_stop(self):
        self.runtime.api["healthy"] = False
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_pg_stopped_no_stop(self):
        self.runtime.db["state"] = "exited"
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_foreign_project(self):
        self.runtime.db["project"] = "d" * 64
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_stop_failure_no_owned_side_effect(self):
        self.runtime.errors["stop"] = "API_STOP_FAILED"
        self.assertBlocked()
        self.assertNotIn("restart", self.runtime.events)
        self.assertTrue(self.runtime.api["state"] == "running")

    def test_lost_response_recovers_owned_stop(self):
        self.runtime.errors["stop"] = "response_lost"
        self.assertBlocked()
        self.assertIn("restart", self.runtime.events)
        self.assertTrue(self.journal.data["api_healthcheck_success"])
        self.assertIsNotNone(self.journal.data["backup_error"])

    def test_stop_timeout_still_recovers(self):
        self.runtime.durations["stop"] = 10
        self.assertBlocked()
        self.assertTrue(self.journal.data["api_restart_success"])

    def test_drain_timeout_still_recovers(self):
        self.runtime.durations["drain"] = 10
        self.assertBlocked()
        self.assertTrue(self.journal.data["api_restart_success"])

    def test_database_failure_recovers(self):
        self.assertBlocked(database=False)
        self.assertTrue(self.journal.data["api_healthcheck_success"])

    def test_pdf_failure_recovers(self):
        self.assertBlocked(documents=False)
        self.assertTrue(self.adapter.db_complete)
        self.assertFalse(self.adapter.pdf_complete)
        self.assertTrue(self.journal.data["api_restart_success"])

    def test_arbitrary_exception_recovers_without_disclosure(self):
        def fault(lease):
            raise ValueError("private-token /private/internal")
        result = self.assertBlocked(callback=fault)
        self.assertTrue(self.journal.data["api_healthcheck_success"])
        self.assertNotIn("private", json.dumps(result))

    def test_primary_and_recovery_failures_preserved(self):
        self.runtime.errors["restart"] = "API_RESTART_FAILED"
        result = self.assertBlocked(database=False)
        self.assertEqual(result["backup_error"], "DB_BACKUP_FAILED")
        self.assertIsNotNone(result["recovery_error"])

    def test_health_failure_is_not_success(self):
        self.runtime.health = "unhealthy"
        self.assertBlocked()
        self.assertTrue(self.journal.data["api_restart_success"])
        self.assertFalse(self.journal.data["api_healthcheck_success"])

    def test_health_unknown_is_not_success(self):
        self.runtime.health = "unknown"
        self.assertBlocked()

    def test_health_without_origin_or_binding(self):
        self.runtime.health_origin = False
        self.runtime.health_binding = False
        self.assertBlocked()

    def test_restart_timeout(self):
        self.runtime.durations["restart"] = 10
        self.assertBlocked()
        self.assertFalse(self.journal.data["api_restart_success"])

    def test_health_timeout(self):
        self.runtime.durations["health"] = 10
        self.assertBlocked()
        self.assertFalse(self.journal.data["api_healthcheck_success"])

    def test_recovery_combined_budget(self):
        budgets = dict(s.DEFAULT_BUDGETS, recovery=3)
        self.controller = s.synthetic_controller(self.runtime, budgets=budgets)
        self.adapter = self.controller.services
        self.runtime.durations.update(restart=2, health=2)
        self.assertBlocked()
        self.assertFalse(self.journal.data["api_healthcheck_success"])

    def test_overall_expired_uses_separate_recovery(self):
        budgets = dict(s.DEFAULT_BUDGETS, overall=2)
        self.controller = s.synthetic_controller(self.runtime, budgets=budgets)
        self.adapter = self.controller.services
        self.runtime.durations["capture"] = 3
        self.assertBlocked()
        self.assertTrue(self.journal.data["api_healthcheck_success"])

    def test_capture_deadline(self):
        self.runtime.durations["capture"] = 20
        self.assertBlocked()
        self.assertTrue(self.journal.data["api_restart_success"])

    def test_lease_recheck_blocks_api_restart_between_endpoints(self):
        def fault(lease):
            self.runtime.interrupt_interval()
            lease.check()
        self.assertBlocked(callback=fault)
        self.assertNotIn("restart", self.runtime.events)

    def test_container_replacement_no_foreign_restart(self):
        def fault(lease):
            self.runtime.replace("api")
            lease.check()
        self.assertBlocked(callback=fault)
        self.assertNotIn("restart", self.runtime.events)

    def test_pg_replacement_blocks_capture_but_recovers_api(self):
        def fault(lease):
            self.runtime.replace("db")
            lease.check()
        self.assertBlocked(callback=fault)
        self.assertIn("restart", self.runtime.events)

    def test_ownership_loss_no_foreign_restart(self):
        def fault(lease):
            self.runtime.owner = "e" * 64
            lease.check()
        self.assertBlocked(callback=fault)
        self.assertNotIn("restart", self.runtime.events)

    def test_foreign_stop_claim_no_restart(self):
        def fault(lease):
            self.runtime.stop_owner = ("f" * 64, RUN)
            lease.check()
        self.assertBlocked(callback=fault)
        self.assertNotIn("restart", self.runtime.events)

    def test_unexpected_running_no_restart(self):
        def fault(lease):
            self.runtime.api["state"] = "running"
            lease.check()
        self.assertBlocked(callback=fault)
        self.assertNotIn("restart", self.runtime.events)

    def test_pg_stops_during_capture(self):
        def fault(lease):
            self.runtime.db["state"] = "exited"
            lease.check()
        self.assertBlocked(callback=fault)
        self.assertIn("restart", self.runtime.events)

    def test_writer_fence_lost(self):
        def fault(lease):
            self.runtime.proofs["other_writers_fenced"] = False
            lease.check()
        self.assertBlocked(callback=fault)
        self.assertTrue(self.journal.data["api_restart_success"])

    def test_clock_reversal_fail_closed(self):
        def fault(lease):
            self.runtime.now -= 1
            lease.check()
        self.assertBlocked(callback=fault)

    def test_future_identity(self):
        self.runtime.api["started"] = 101
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_stale_evidence(self):
        self.runtime.evidence_age = 1
        self.assertBlocked()
        self.assertNotIn("capture", self.runtime.events)

    def test_future_evidence(self):
        self.runtime.evidence_future = True
        self.assertBlocked()

    def test_exit_code_only_insufficient(self):
        self.runtime.proofs = {}
        self.assertBlocked()
        self.assertTrue(self.journal.data["api_restart_success"])

    def test_forced_exit_rejected(self):
        self.runtime.forced = True
        self.assertBlocked()

    def test_oom_rejected(self):
        self.runtime.oom = True
        self.assertBlocked()

    def test_shutdown_timeout_evidence_rejected(self):
        self.runtime.timeout = True
        self.assertBlocked()

    def test_exit_zero_alone_does_not_override_missing_db_proof(self):
        self.runtime.exit_code = 0
        self.runtime.proofs["db_recorded"] = False
        self.assertBlocked()

    def test_duplicate_controller_execution(self):
        self.execute()
        self.assertIsNone(self.error)
        self.assertBlocked()
        self.assertEqual(self.runtime.events.count("stop"), 1)

    def test_operational_cfg_cannot_use_synthetic_adapter(self):
        with self.assertRaisesRegex(b.BackupError, "SERVICE_CONTROL_DISABLED"):
            self.adapter.initial_api({"project_name": "production"})

    def test_operational_factory_always_disabled(self):
        with self.assertRaisesRegex(b.BackupError, "CONSISTENCY_ADAPTER_UNAVAILABLE"):
            s.operational_controller({"enabled": True, "scope": "synthetic_only"})

    def test_default_command_is_safe_fixed_output(self):
        output = io.StringIO()
        with patch("sys.stdout", output), patch("subprocess.Popen", side_effect=AssertionError("process")):
            self.assertEqual(s.main(["--path", "private-secret"]), 2)
        self.assertEqual(json.loads(output.getvalue()), {"error": "CONSISTENCY_ADAPTER_UNAVAILABLE",
                                                       "operational_evidence_verified": False})
        self.assertNotIn("private-secret", output.getvalue())

    def test_actual_create_block_unchanged(self):
        with patch.object(b, "load_config", return_value={}):
            with self.assertRaisesRegex(b.BackupError, "CONSISTENCY_ADAPTER_UNAVAILABLE"):
                b.create("synthetic-config")

    def test_synthetic_adapter_refuses_full_backup_cfg(self):
        with patch.object(b, "load_config", return_value={"backup_root": "not-accessed"}):
            with self.assertRaisesRegex(b.BackupError, "SERVICE_CONTROL_DISABLED"):
                self.adapter.initial_api(b.load_config("synthetic-config"))

    def test_unknown_exception_text_not_in_result(self):
        result = self.adapter.result(primary_error="secret /private/data", recovery_error="token")
        self.assertEqual(result["backup_error"], "UNKNOWN")
        self.assertEqual(result["recovery_error"], "UNKNOWN")
        self.assertNotIn("secret", json.dumps(result))

    def test_output_allowlist_and_no_operational_success(self):
        result = self.execute()
        self.assertEqual(set(result), {"format", "scope", "phase", "simulated_success", "backup_error",
            "recovery_error", "transitions", "db_capture_simulated", "pdf_capture_simulated",
            "operational_evidence_verified", "consistency_verified", "publication_authorized",
            "notification_sent", "delivery_verified", "license_review_complete"})
        for name in ("operational_evidence_verified", "consistency_verified", "publication_authorized",
                     "notification_sent", "delivery_verified", "license_review_complete"):
            self.assertIs(result[name], False)

    def test_invalid_transition_rejected(self):
        with self.assertRaisesRegex(b.BackupError, "STATE_TRANSITION_INVALID"):
            self.adapter.transition("service_recovered")

    def test_capture_before_drain_rejected(self):
        with self.assertRaisesRegex(b.BackupError, "STATE_TRANSITION_INVALID"):
            self.adapter.capture_result(database=True, documents=True)

    def test_fake_service_name_rejected(self):
        self.runtime.api["service"] = "web"
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_multiple_container_input_rejected(self):
        self.runtime.api = [self.runtime.api, copy.deepcopy(self.runtime.api)]
        self.assertBlocked()

    def test_mutable_source_fixture_not_operational_proof(self):
        self.runtime.scope = "operational"
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_cancellation_during_stop_recovers(self):
        self.runtime.cancel_at = "stop"
        self.assertBlocked()
        self.assertTrue(self.journal.data["api_healthcheck_success"])

    def test_cancellation_during_drain_recovers(self):
        self.runtime.cancel_at = "drain"
        self.assertBlocked()
        self.assertTrue(self.journal.data["api_healthcheck_success"])

    def test_cancellation_during_capture_recovers(self):
        self.runtime.cancel_at = "capture"
        self.assertBlocked()
        self.assertTrue(self.journal.data["api_healthcheck_success"])

    def test_cancellation_before_stop_has_no_recovery_responsibility(self):
        self.runtime.cancel_at = "preflight"
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)
        self.assertNotIn("restart", self.runtime.events)

    def test_repeat_cancellation_does_not_cancel_recovery(self):
        with self.assertRaisesRegex(b.BackupError, "BACKUP_CANCELLED"):
            with self.window():
                cancellation = b.CURRENT_CANCEL.get()
                cancellation.requested = True
                self.assertRaises(b.BackupError, b.pg.checkpoint)
                cancellation.requested = True
        self.assertTrue(self.journal.data["api_healthcheck_success"])

    def test_db_is_never_control_target(self):
        before = copy.deepcopy(self.runtime.db)
        self.execute()
        self.assertEqual(before, self.runtime.db)
        self.assertFalse(any("db" in x or "postgres" in x for x in self.runtime.events))

    def test_unknown_initial_state(self):
        self.runtime.api["state"] = "unknown"
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_restarting_initial_state(self):
        self.runtime.api["state"] = "restarting"
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_lock_busy_prevents_stop(self):
        self.runtime.busy = True
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_unknown_owner_state_prevents_stop(self):
        self.runtime.owner_valid = None
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_unknown_lock_state_prevents_stop(self):
        self.runtime.busy = None
        self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)

    def test_stop_receipt_foreign_run(self):
        with self.assertRaises(b.BackupError):
            with self.window():
                with self.assertRaisesRegex(b.BackupError, "STOP_OWNERSHIP_UNKNOWN"):
                    self.adapter.stop_receipt(CFG, self.runtime.api["container"],
                                              "20261125T023000Z_" + "c" * 32, timeout=1)


    def test_restart_receipt_foreign_container(self):
        with self.assertRaises(b.BackupError):
            with self.window():
                receipt = dict(self.adapter.receipt, api_id="c" * 64)
                with self.assertRaisesRegex(b.BackupError, "STOP_OWNERSHIP_UNKNOWN"):
                    self.adapter.restart_api(CFG, receipt, timeout=1)


    def test_health_instance_replacement_is_failure(self):
        original = self.runtime.step
        def step(stage, **kwargs):
            original(stage, **kwargs)
            if stage == "health":
                self.runtime.replace("api")
        with patch.object(self.runtime, "step", side_effect=step):
            self.assertBlocked()
        self.assertFalse(self.journal.data["api_healthcheck_success"])

    def test_health_ownership_loss_is_failure(self):
        original = self.runtime.step
        def step(stage, **kwargs):
            original(stage, **kwargs)
            if stage == "health":
                self.runtime.owner = "d" * 64
        with patch.object(self.runtime, "step", side_effect=step):
            self.assertBlocked()
        self.assertFalse(self.journal.data["api_healthcheck_success"])

    def test_recovery_cancellation_is_deferred(self):
        self.runtime.cancel_at = "restart"
        self.execute()
        self.assertIsNone(self.error)
        self.assertTrue(self.journal.data["api_healthcheck_success"])

    def test_health_cancellation_is_deferred(self):
        self.runtime.cancel_at = "health"
        self.execute()
        self.assertIsNone(self.error)
        self.assertTrue(self.journal.data["api_healthcheck_success"])

    def test_capture_failure_does_not_publish(self):
        self.assertBlocked(documents=False)
        self.assertFalse(self.adapter.result(primary_error="PDF_BACKUP_FAILED")["publication_authorized"])

    def test_journal_failure_does_not_skip_recovery(self):
        original = self.journal.update
        def update(**values):
            if values.get("api_shutdown_verified"):
                b.fail("JOURNAL_WRITE_FAILED")
            original(**values)
        with patch.object(self.journal, "update", side_effect=update):
            self.assertBlocked()
        self.assertTrue(self.journal.data["api_healthcheck_success"])

    def test_untrusted_transport_object_rejected(self):
        with self.assertRaisesRegex(b.BackupError, "SERVICE_CONTROL_DISABLED"):
            s.synthetic_controller(object())

    def test_missing_time_budget_rejected(self):
        budgets = dict(s.DEFAULT_BUDGETS)
        del budgets["health"]
        with self.assertRaisesRegex(b.BackupError, "TIME_INVALID"):
            s.synthetic_controller(self.runtime, budgets=budgets)

    def test_input_exception_objects_are_not_serialized(self):
        result = self.adapter.result(primary_error={"token": "secret"})
        self.assertEqual(result["backup_error"], "UNKNOWN")
        self.assertNotIn("secret", json.dumps(result))

    def test_true_zero_exit_code_is_not_integer(self):
        self.runtime.exit_code = False
        self.assertBlocked()

    def test_default_and_simulated_paths_have_no_transport_calls(self):
        import socket
        with patch("subprocess.Popen", side_effect=AssertionError("process")), \
                patch.object(socket, "socket", side_effect=AssertionError("network")):
            self.execute()
        self.assertIsNone(self.error)

    def test_preflight_error_is_structured_even_without_old_journal_error(self):
        self.runtime.api["state"] = "unknown"
        result = self.assertBlocked()
        self.assertEqual(result["backup_error"], "API_INITIAL_STATE_UNKNOWN")

    def test_invalid_proof_container_is_fixed_error(self):
        self.runtime.proofs = None
        result = self.assertBlocked()
        self.assertEqual(result["backup_error"], "SHUTDOWN_UNVERIFIED")

    def test_boolean_evidence_age_rejected(self):
        self.runtime.evidence_age = False
        self.assertBlocked()

    def test_unknown_future_evidence_flag_rejected(self):
        self.runtime.evidence_future = None
        self.assertBlocked()

    def test_proof_shape_loss_during_capture(self):
        def change(lease):
            self.runtime.proofs = None
            lease.check()
        result = self.assertBlocked(callback=change)
        self.assertEqual(result["backup_error"], "CONSISTENCY_LOST")
        self.assertTrue(self.journal.data["api_restart_success"])

    def test_db_query_exception_sanitized_and_api_recovery_attempted(self):
        original = self.adapter.postgres_running
        calls = []
        def query(cfg):
            calls.append(1)
            if len(calls) == 4:
                raise RuntimeError("token private database details")
            return original(cfg)
        with patch.object(self.adapter, "postgres_running", side_effect=query):
            result = self.assertBlocked()
        self.assertNotIn("private", json.dumps(result))
        self.assertIn("restart", self.runtime.events)

    def test_postcapture_recheck_prevents_success(self):
        try:
            with self.window():
                self.adapter.capture_result(database=True, documents=True)
                self.runtime.proofs["db_recorded"] = False
        except b.BackupError:
            pass
        else:
            self.fail("postcapture evidence loss accepted")
        result = self.adapter.result()
        self.assertFalse(result["simulated_success"])
        self.assertFalse(result["publication_authorized"])
        self.assertTrue(self.journal.data["api_restart_success"])

    def test_no_false_recovery_on_external_restart_with_same_name(self):
        def change(lease):
            self.runtime.api.update(state="running", started=99)
            lease.check()
        result = self.assertBlocked(callback=change)
        self.assertIsNotNone(result["recovery_error"])
        self.assertNotIn("restart", self.runtime.events)

    def test_failed_capture_cannot_be_retried_or_promoted(self):
        with self.assertRaises(b.BackupError):
            with self.window():
                with self.assertRaisesRegex(b.BackupError, "DB_BACKUP_FAILED"):
                    self.adapter.capture_result(database=False, documents=False)
                self.adapter.capture_result(database=True, documents=True)
        self.assertFalse(self.adapter.db_complete)
        self.assertFalse(self.adapter.result()["simulated_success"])
        self.assertTrue(self.journal.data["api_restart_success"])

    def test_successful_capture_cannot_be_repeated(self):
        with self.assertRaises(b.BackupError):
            with self.window():
                self.adapter.capture_result(database=True, documents=True)
                self.adapter.capture_result(database=True, documents=True)
        self.assertEqual(self.runtime.events.count("capture"), 1)

    def test_stop_receipt_generation_loss_reconciles_owned_intent(self):
        self.runtime.errors["stop"] = "receipt_lost"
        result = self.assertBlocked()
        self.assertTrue(self.journal.data["api_healthcheck_success"])
        self.assertEqual(result["backup_error"], "API_STOP_FAILED")
        self.assertEqual(self.runtime.events.count("restart"), 1)

    def test_restart_response_loss_is_unknown_recovery_not_success(self):
        self.runtime.errors["restart"] = "response_lost"
        result = self.assertBlocked()
        self.assertEqual(self.runtime.api["state"], "running")
        self.assertTrue(self.adapter.db_complete)
        self.assertTrue(self.adapter.pdf_complete)
        self.assertEqual(result["recovery_error"], "API_RESTART_RESPONSE_LOST")
        self.assertFalse(result["publication_authorized"])
        self.assertNotIn("health", self.runtime.events)
        with self.assertRaises(b.BackupError):
            self.adapter.restart_api(CFG, self.adapter.receipt, timeout=1)
        self.assertEqual(self.runtime.events.count("restart"), 1)

    def test_writer_fence_release_and_restore_is_detected(self):
        def change(lease):
            self.runtime.proofs["other_writers_fenced"] = False
            self.runtime.proofs["other_writers_fenced"] = True
            lease.check()
        self.assertBlocked(callback=change)
        self.assertTrue(self.journal.data["api_restart_success"])

    def test_owner_replacement_and_restore_is_detected(self):
        def change(lease):
            owner = self.runtime.owner
            self.runtime.owner = "c" * 64
            self.runtime.owner = owner
            lease.check()
        self.assertBlocked(callback=change)
        self.assertNotIn("restart", self.runtime.events)

    def test_db_stop_and_restart_same_identity_is_detected(self):
        def change(lease):
            self.runtime.db["state"] = "exited"
            self.runtime.db["state"] = "running"
            lease.check()
        self.assertBlocked(callback=change)
        self.assertIn("restart", self.runtime.events)

    def test_api_restart_and_restop_same_identity_is_detected(self):
        def change(lease):
            self.runtime.api["state"] = "running"
            self.runtime.api["state"] = "exited"
            lease.check()
        self.assertBlocked(callback=change)
        self.assertNotIn("restart", self.runtime.events)

    def test_epoch_change_and_reset_is_detected(self):
        def change(lease):
            self.runtime.api["epoch"] = 1
            self.runtime.api["epoch"] = 0
            lease.check()
        self.assertBlocked(callback=change)
        self.assertNotIn("restart", self.runtime.events)

    def test_proof_clear_and_restore_is_detected(self):
        def change(lease):
            proof = dict(self.runtime.proofs)
            self.runtime.proofs.clear()
            self.runtime.proofs.update(proof)
            lease.check()
        self.assertBlocked(callback=change)

    def test_stop_owner_swap_restore_is_detected(self):
        def change(lease):
            claim = self.runtime.stop_owner
            self.runtime.stop_owner = ("f" * 64, RUN)
            self.runtime.stop_owner = claim
            lease.check()
        self.assertBlocked(callback=change)
        self.assertNotIn("restart", self.runtime.events)

    def test_stale_drain_evidence_during_capture_is_rejected(self):
        def change(lease):
            self.runtime.evidence_age = 1
            lease.check()
        self.assertBlocked(callback=change)

    def test_future_drain_evidence_during_capture_is_rejected(self):
        def change(lease):
            self.runtime.evidence_future = True
            lease.check()
        self.assertBlocked(callback=change)

    def test_drain_evidence_bound_to_this_run(self):
        original = self.runtime.step
        def step(stage, **kwargs):
            original(stage, **kwargs)
            if stage == "drain":
                self.runtime.drain_context["run"] = "20261125T023000Z_" + "f" * 32
        with patch.object(self.runtime, "step", side_effect=step):
            self.assertBlocked()
        self.assertNotIn("capture", self.runtime.events)

    def test_healthy_stable_binding_does_not_claim_origin_authentication(self):
        self.runtime.health_origin = False
        self.runtime.health_binding = True
        result = self.execute()
        self.assertIsNone(self.error)
        self.assertTrue(result["simulated_success"])
        self.assertIs(self.runtime.health_origin, False)
        self.assertFalse(result["operational_evidence_verified"])

    def test_health_of_other_service_rejected(self):
        self.runtime.health_service = "web"
        self.assertBlocked()

    def test_degraded_health_is_not_recovered(self):
        self.runtime.health = "degraded"
        self.assertBlocked()

    def test_failure_cannot_be_hidden_by_caller_supplied_success(self):
        self.runtime.errors["restart"] = "response_lost"
        self.assertBlocked()
        result = self.adapter.result(primary_error=None, recovery_error=None)
        self.assertFalse(result["simulated_success"])

    def test_recovery_budget_expired_before_health_skips_work(self):
        self.adapter.budgets["recovery"] = 1
        original = self.runtime.step
        def step(stage, **kwargs):
            original(stage, **kwargs)
            if stage == "restart":
                self.runtime.now += 0.5
        original_health = self.adapter.api_healthy
        def health(*args, **kwargs):
            self.runtime.now += 0.5
            return original_health(*args, **kwargs)
        with patch.object(self.runtime, "step", side_effect=step), \
                patch.object(self.adapter, "api_healthy", side_effect=health):
            self.assertBlocked()
        self.assertNotIn("health", self.runtime.events)

    def test_overall_expired_before_stop_has_no_side_effect(self):
        self.adapter.budgets["overall"] = 1
        original = self.adapter.postgres_running
        def observe(cfg):
            value = original(cfg)
            self.runtime.now += 1
            return value
        with patch.object(self.adapter, "postgres_running", side_effect=observe):
            self.assertBlocked()
        self.assertNotIn("stop", self.runtime.events)
        self.assertNotIn("restart", self.runtime.events)

    def test_exception_traceback_does_not_include_sensitive_cause(self):
        import traceback
        with patch.object(self.runtime, "step", side_effect=RuntimeError("PRIVATE_TOKEN_RAW")):
            try:
                self.adapter.initial_api(CFG)
            except b.BackupError as error:
                rendered = "".join(traceback.format_exception(error))
                self.assertNotIn("PRIVATE_TOKEN_RAW", rendered)
                self.assertEqual(str(error), "UNKNOWN")
            else:
                self.fail("unexpected exception was not sanitized")

    def test_history_count_bound(self):
        self.runtime._history["proofs"] = 1000000
        with self.assertRaisesRegex(b.BackupError, "SIMULATION_INVALID"):
            self.runtime.proofs["http_drained"] = False

    def test_untrusted_mapping_class_cannot_be_operational_config(self):
        class Config(dict):
            pass
        with self.assertRaisesRegex(b.BackupError, "SERVICE_CONTROL_DISABLED"):
            self.adapter.initial_api(Config(scope="synthetic_only"))

    def test_recovered_error_does_not_discard_captured_material_flags(self):
        self.runtime.errors["restart"] = "API_RESTART_FAILED"
        result = self.assertBlocked()
        self.assertTrue(result["db_capture_simulated"])
        self.assertTrue(result["pdf_capture_simulated"])
        self.assertFalse(result["publication_authorized"])

    def test_deadline_just_before_stop_limit_succeeds(self):
        self.runtime.durations["stop"] = 9.999
        self.execute()
        self.assertIsNone(self.error)

    def test_deadline_just_after_stop_limit_recovers(self):
        self.runtime.durations["stop"] = 10.001
        self.assertBlocked()
        self.assertTrue(self.journal.data["api_healthcheck_success"])

    def test_unknown_health_binding_boolean_rejected(self):
        self.runtime.health_binding = 1
        self.assertBlocked()

    def test_invalid_transition_type_has_fixed_error(self):
        with self.assertRaisesRegex(b.BackupError, "STATE_TRANSITION_INVALID"):
            self.adapter.transition({})

    def test_drain_context_from_another_container_rejected(self):
        original = self.runtime.step
        def step(stage, **kwargs):
            original(stage, **kwargs)
            if stage == "drain":
                self.runtime.drain_context["api"] = "f" * 64
        with patch.object(self.runtime, "step", side_effect=step):
            self.assertBlocked()

    def test_earlier_failure_survives_additional_invalid_calls(self):
        self.runtime.errors["stop"] = "API_STOP_FAILED"
        self.assertBlocked()
        with self.assertRaises(b.BackupError):
            self.adapter.capture_result(database=True, documents=True)
        self.assertEqual(self.adapter.result()["backup_error"], "API_STOP_FAILED")

    def test_exception_after_capture_cannot_become_default_result_success(self):
        with self.assertRaisesRegex(b.BackupError, "UNKNOWN"):
            with self.window():
                self.adapter.capture_result(database=True, documents=True)
                raise ValueError("PRIVATE_CALLBACK_ERROR")
        result = self.adapter.result()
        self.assertFalse(result["simulated_success"])
        self.assertEqual(result["backup_error"], "UNKNOWN")
        self.assertTrue(self.journal.data["api_healthcheck_success"])
        self.assertNotIn("PRIVATE_CALLBACK_ERROR", json.dumps(result))

    def test_recovered_phase_alone_is_not_controller_completion(self):
        self.adapter.phase = "service_recovered"
        self.adapter.db_complete = self.adapter.pdf_complete = True
        self.assertFalse(self.adapter.result()["simulated_success"])

    def test_controller_failure_cannot_be_hidden_by_none_error_arguments(self):
        with self.assertRaises(b.BackupError):
            with self.window():
                self.adapter.capture_result(database=True, documents=True)
                b.fail("PUBLICATION_BLOCKED")
        result = self.adapter.result(primary_error=None, recovery_error=None)
        self.assertFalse(result["simulated_success"])
        self.assertEqual(result["backup_error"], "PUBLICATION_BLOCKED")


def add_health_context_case(field, value):
    def test(self):
        context = {"scope": "synthetic_only", "service": "api", "container": "1" * 64, "run": RUN,
                   "observed_at": 100.0, "origin_verified": False,
                   "container_response_association": "stable_local_binding"}
        context[field] = value
        self.runtime.health_context = context
        self.assertBlocked()
        self.assertFalse(self.journal.data["api_healthcheck_success"])
    return test


for index, (field, value) in enumerate((
        ("container", "f" * 64), ("run", "20261125T023000Z_" + "f" * 32),
        ("observed_at", 99.0), ("observed_at", 101.0), ("observed_at", True),
        ("origin_verified", 1), ("container_response_association", "unverified"),
        ("scope", "operational"), ("service", "web"))):
    setattr(ServiceTests, "test_health_context_rejects_" + str(index), add_health_context_case(field, value))



def add_restored_evidence_case(field, value):
    def test(self):
        def change(lease):
            old = getattr(self.runtime, field)
            setattr(self.runtime, field, value)
            setattr(self.runtime, field, old)
            lease.check()
        self.assertBlocked(callback=change)
        self.assertTrue(self.journal.data["api_restart_success"])
    return test


for field, value in (("evidence_age", 1), ("forced", True), ("timeout", True)):
    setattr(ServiceTests, "test_restored_" + field + "_still_invalid", add_restored_evidence_case(field, value))


def add_proof_case(field):
    def test(self):
        self.runtime.proofs[field] = None
        self.assertBlocked()
        self.assertNotIn("capture", self.runtime.events)
        self.assertTrue(self.journal.data["api_restart_success"])
    return test


for field in s.PROOFS:
    setattr(ServiceTests, "test_missing_" + field, add_proof_case(field))


def add_budget_case(value):
    def test(self):
        with self.assertRaisesRegex(b.BackupError, "TIME_INVALID"):
            s.synthetic_controller(self.runtime, budgets=dict(s.DEFAULT_BUDGETS, stop=value))
    return test


for index, value in enumerate((0, -1, True, float("nan"), float("inf"), "10", 3601, 10**1000)):
    setattr(ServiceTests, "test_invalid_budget_" + str(index), add_budget_case(value))


def add_identity_case(field, value):
    def test(self):
        def fault(lease):
            self.runtime.api[field] = value
            lease.check()
        self.assertBlocked(callback=fault)
        self.assertNotIn("restart", self.runtime.events)
    return test


for field, value in (("created", 0.0), ("started", 3.0), ("restarts", 1), ("project", "c" * 64)):
    setattr(ServiceTests, "test_changed_" + field, add_identity_case(field, value))


if __name__ == "__main__":
    unittest.main()

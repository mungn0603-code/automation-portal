"""F19-4 synthetic schedules, private journals and mock postprocessing only."""
import ast
import contextlib
import copy
import importlib.util
import io
import json
from pathlib import Path
import plistlib
import threading
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("f19_scheduler_tests", ROOT / "ops/backup_scheduler.py")
q = importlib.util.module_from_spec(spec)
spec.loader.exec_module(q)
import test_backup_retention as fixtures

RUN = "20261125T023000Z_" + "a"*32
OWNER = "a"*64

def request(**updates):
    return {"run_id": RUN, "requested_at": "2026-11-25T02:30:00+09:00",
            "trigger": "schedule", "timezone": "Asia/Seoul", "policy_approved": True,
            "overall_seconds": 60, **updates}

def schedule(**updates):
    return {"hour": 2, "minute": 30, "timezone": "Asia/Seoul", "account": "portal",
            "python": "/opt/ax/venv/bin/python3", "script": "/opt/ax/ops/backup_scheduler.py",
            "working_directory": "/opt/ax", "output_directory": "/opt/ax-output", **updates}

def retention():
    now = q.instant(request()["requested_at"])
    return {"policy": fixtures.policy(), "catalog": fixtures.catalog(now=now),
            "now": now, "previous": None}

class SchedulerTests(unittest.TestCase):
    def execute(self, **kwargs):
        kwargs.setdefault("registry", q.RunRegistry())
        kwargs.setdefault("retention_input", retention())
        return q.simulate(request(), **kwargs)

    def assert_failed(self, result, code):
        self.assertEqual(("failed", 1, False),
                         (result["status"], result["exit_code"], result["simulated_success"]))
        self.assertIn(code, [f["code"] for f in result["failures"]])
        self.assertTrue(result["events"])
        self.assertFalse(result["notification_sent"])
        self.assertFalse(result["delivery_verified"])

    def test_normal_order_and_existing_controller(self):
        runtime = q.s.SyntheticRuntime()
        with patch.object(q.s, "synthetic_controller", wraps=q.s.synthetic_controller) as called:
            result = self.execute(runtime=runtime)
        called.assert_called_once()
        self.assertTrue(result["simulated_success"], result)
        self.assertEqual(list(q.s.STAGES) + list(q.POST), result["stages"])
        self.assertEqual("running", runtime.db["state"])
        self.assertEqual("running", runtime.api["state"])
        self.assertEqual([], result["events"])
        self.assertEqual("simulated_plan", result["retention"]["status"])
        self.assertFalse(result["retention"]["executable"])
        self.assertFalse(result["local_complete"])
        self.assertFalse(result["consistency_verified"])

    def test_manual_uses_same_admission(self):
        registry = q.RunRegistry()
        registry.acquire(RUN, OWNER)
        result = q.simulate(request(trigger="manual"), registry=registry)
        self.assert_failed(result, "BACKUP_ALREADY_RUNNING")
        self.assertEqual((RUN, OWNER), registry.active)

    def test_repeated_run_id_not_retried(self):
        registry = q.RunRegistry()
        self.assertTrue(self.execute(registry=registry)["simulated_success"])
        self.assert_failed(self.execute(registry=registry), "RUN_ID_REUSED")

    def test_prior_busy_state_not_deleted(self):
        registry = q.RunRegistry()
        registry.active = ("other-run", OWNER)
        self.assert_failed(self.execute(registry=registry), "BACKUP_ALREADY_RUNNING")
        self.assertEqual(("other-run", OWNER), registry.active)

    def test_owner_mismatch_not_cleared(self):
        registry = q.RunRegistry()
        registry.acquire(RUN, OWNER)
        with self.assertRaisesRegex(q.SchedulerError, "RUN_OWNERSHIP_UNKNOWN"):
            registry.release(RUN, "b"*64)
        self.assertEqual((RUN, OWNER), registry.active)

    def test_registry_limit_blocks_without_eviction(self):
        registry = q.RunRegistry()
        registry.used = {"synthetic-"+str(i) for i in range(q.MAX_RUNS)}
        self.assert_failed(self.execute(registry=registry), "RUN_STATE_FULL")
        self.assertEqual(q.MAX_RUNS, len(registry.used))

    def test_simultaneous_admission_single_winner(self):
        registry = q.RunRegistry()
        barrier = threading.Barrier(2)
        outcomes = []
        def enter():
            barrier.wait()
            try:
                registry.acquire(RUN, OWNER)
                outcomes.append("acquired")
            except q.SchedulerError as error:
                outcomes.append(error.args[0])
        threads = [threading.Thread(target=enter) for _ in range(2)]
        for thread in threads: thread.start()
        for thread in threads: thread.join(timeout=3)
        self.assertCountEqual(["acquired", "BACKUP_ALREADY_RUNNING"], outcomes)
        registry.release(RUN, OWNER)

    def test_capture_failure_and_recovery_failure_preserved(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors.update(capture="DB_BACKUP_FAILED", restart="API_RESTART_FAILED")
        result = self.execute(runtime=runtime)
        self.assert_failed(result, "DB_BACKUP_FAILED")
        self.assert_failed(result, "API_RESTART_FAILED")
        self.assertEqual(2, len(result["events"]))
        self.assertTrue(all(e["severity"] == "critical" for e in result["events"]))
        self.assertNotIn("publication", result["stages"])

    def test_global_deadline_does_not_block_recovery(self):
        runtime = q.s.SyntheticRuntime()
        runtime.durations["capture"] = 2
        result = q.simulate(request(overall_seconds=1), runtime=runtime,
                            registry=q.RunRegistry(), retention_input=retention())
        self.assert_failed(result, "BACKUP_TIMEOUT")
        self.assertEqual("service_recovered", result["service"]["phase"])
        self.assertEqual(["restart", "health"], runtime.events[-2:])
        self.assertNotIn("publication", result["stages"])

    def test_repeated_cancellation_during_recovery_deferred(self):
        runtime = q.s.SyntheticRuntime()
        original = runtime.step
        def step(stage, **kwargs):
            if stage in ("capture", "restart", "health"):
                q.b.CURRENT_CANCEL.get().request(None, None)
            original(stage, **kwargs)
        with patch.object(runtime, "step", side_effect=step):
            result = self.execute(runtime=runtime)
        self.assert_failed(result, "BACKUP_CANCELLED")
        self.assertEqual("service_recovered", result["service"]["phase"])

    def test_independent_recovery_budget_enforced(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors["capture"] = "DB_BACKUP_FAILED"
        runtime.durations["restart"] = 5
        limits = dict(q.s.DEFAULT_BUDGETS, recovery=2)
        result = self.execute(runtime=runtime, budgets=limits)
        self.assert_failed(result, "DB_BACKUP_FAILED")
        self.assertTrue(result["service"]["recovery_error"])
        self.assertFalse(result["simulated_success"])

    def test_restart_response_lost_not_success(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors["restart"] = "response_lost"
        result = self.execute(runtime=runtime)
        self.assert_failed(result, "API_RESTART_RESPONSE_LOST")
        self.assertEqual(1, runtime.events.count("restart"))
        self.assertNotIn("publication", result["stages"])

    def test_initially_stopped_not_started(self):
        runtime = q.s.SyntheticRuntime()
        runtime.api.update(state="exited", healthy=False, finished=3)
        result = self.execute(runtime=runtime)
        self.assert_failed(result, "API_INITIALLY_STOPPED")
        self.assertNotIn("restart", runtime.events)

    def test_drain_false_never_postprocesses(self):
        runtime = q.s.SyntheticRuntime()
        runtime.proofs["background_drained"] = False
        result = self.execute(runtime=runtime)
        self.assert_failed(result, "SHUTDOWN_UNVERIFIED")
        self.assertNotIn("publication", result["stages"])

    def test_other_writers_not_fenced(self):
        runtime = q.s.SyntheticRuntime()
        runtime.proofs["other_writers_fenced"] = False
        self.assert_failed(self.execute(runtime=runtime), "SHUTDOWN_UNVERIFIED")

    def test_writer_fencing_failure_has_distinct_stage(self):
        runtime = q.s.SyntheticRuntime()
        runtime.proofs["other_writers_fenced"] = False
        result = self.execute(runtime=runtime)
        self.assertEqual("writer_fencing", result["failures"][0]["stage"])
        self.assertEqual("SHUTDOWN_UNVERIFIED", result["failures"][0]["code"])
        self.assertEqual("writer_fencing", result["events"][0]["stage"])

    def test_http_drain_failure_retains_drain_stage(self):
        runtime = q.s.SyntheticRuntime()
        runtime.proofs["http_drained"] = False
        result = self.execute(runtime=runtime)
        self.assertEqual("drain", result["failures"][0]["stage"])
        self.assertEqual("SHUTDOWN_UNVERIFIED", result["failures"][0]["code"])

    def test_capture_failure_recovers_before_postprocess(self):
        runtime, post = q.s.SyntheticRuntime(), q.SyntheticPostprocess()
        runtime.errors["capture"] = "PDF_BACKUP_FAILED"
        result = self.execute(runtime=runtime, postprocess=post)
        self.assert_failed(result, "PDF_BACKUP_FAILED")
        self.assertEqual("service_recovered", result["service"]["phase"])
        self.assertEqual([], post.calls)

    def test_postprocessing_timeout_after_recovery(self):
        post = q.SyntheticPostprocess()
        post.durations["compression"] = 60
        result = self.execute(postprocess=post)
        self.assert_failed(result, "BACKUP_TIMEOUT")
        self.assertEqual("service_recovered", result["service"]["phase"])

    def test_postprocess_cancel_not_retried(self):
        post = q.SyntheticPostprocess()
        post.cancel_at = "external_copy"
        result = self.execute(postprocess=post)
        self.assert_failed(result, "BACKUP_CANCELLED")
        self.assertEqual(1, post.calls.count("external_copy"))
        self.assertNotIn("retention", post.calls)

    def test_missing_retention_policy_not_autoapproved(self):
        self.assert_failed(self.execute(retention_input=None), "RETENTION_POLICY_UNCONFIRMED")

    def test_unconfirmed_retention_policy_no_deletion(self):
        args = retention()
        args["policy"]["monthly_full_set"] = None
        result = self.execute(retention_input=args)
        self.assert_failed(result, "RETENTION_FAILED")
        self.assertIsNone(result["retention"])

    def test_primary_exception_text_not_exposed(self):
        with patch.object(q.s, "synthetic_controller", side_effect=RuntimeError("/private/test-token")):
            result = self.execute()
        self.assertNotIn("/private/test-token", q.render(result))
        self.assert_failed(result, "UNKNOWN")

    def test_runtime_type_cannot_enable_operational_transport(self):
        self.assert_failed(self.execute(runtime=object()), "INPUT_INVALID")

    def test_no_postprocess_subclass_injection(self):
        class Other(q.SyntheticPostprocess): pass
        self.assert_failed(self.execute(postprocess=Other()), "INPUT_INVALID")

    def test_registry_released_on_failure_but_id_remembered(self):
        registry, runtime = q.RunRegistry(), q.s.SyntheticRuntime()
        runtime.errors["stop"] = "API_STOP_FAILED"
        self.execute(registry=registry, runtime=runtime)
        self.assertIsNone(registry.active)
        self.assertIn(RUN, registry.used)

    def test_event_determinism_and_dedup(self):
        result = q.template()
        result.update(run_id=RUN, requested_at=request()["requested_at"])
        q.add_failure(result, "capture", "DB_BACKUP_FAILED")
        q.add_failure(result, "capture", "DB_BACKUP_FAILED")
        q.events_for(result, "recovered")
        first = copy.deepcopy(result["events"])
        q.events_for(result, "recovered")
        self.assertEqual(first, result["events"])
        self.assertEqual(1, len(first))

    def test_different_event_id_dimensions(self):
        values = [
            q.failure_event(run, request()["requested_at"], stage, code, "recovered")["event_id"]
            for run, stage, code in ((RUN, "capture", "DB_BACKUP_FAILED"),
                                     (RUN, "capture", "PDF_BACKUP_FAILED"),
                                     (RUN, "restart", "API_RESTART_FAILED"),
                                     (RUN.replace("a"*32, "b"*32), "capture", "DB_BACKUP_FAILED"))]
        self.assertEqual(4, len(set(values)))

    def test_event_is_not_ack(self):
        event = q.failure_event(RUN, request()["requested_at"], "capture", "DB_BACKUP_FAILED", "recovered")
        self.assertTrue(event["notification_generated"])
        self.assertFalse(event["notification_sent"])
        self.assertFalse(event["delivery_verified"])

    def test_recovery_priority_and_time_measurements(self):
        runtime = q.s.SyntheticRuntime()
        runtime.durations.update(stop=1, drain=1, capture=1, restart=1, health=1)
        result = self.execute(runtime=runtime)
        self.assertEqual(5, result["api_downtime_seconds"])
        self.assertEqual(5, result["total_seconds"])

    def test_cli_blocked_without_reads_or_transports(self):
        with patch.object(q, "simulate") as simulated, patch.object(q, "launchd_template") as launch, \
                contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(2, q.main(["--scheduled-request"]))
        simulated.assert_not_called()
        launch.assert_not_called()
        value = json.loads(output.getvalue())
        self.assertEqual("operational_blocked", value["scope"])
        self.assertEqual(["CONSISTENCY_ADAPTER_UNAVAILABLE", "STORAGE_ADAPTER_UNAVAILABLE"],
                         [f["code"] for f in value["failures"]])

    def test_cli_bad_argument_not_echoed(self):
        with contextlib.redirect_stdout(io.StringIO()) as output, \
                contextlib.redirect_stderr(io.StringIO()) as error:
            self.assertEqual(2, q.main(["--token=private-sentinel"]))
        self.assertNotIn("private-sentinel", output.getvalue()+error.getvalue())

    def test_result_flags_and_roundtrip(self):
        result = self.execute()
        self.assertEqual(result, json.loads(q.render(result)))
        for key in ("operational_execution", "local_complete", "consistency_verified",
                    "external_verified", "restore_verified", "publication_authorized",
                    "notification_sent", "delivery_verified", "state_persistence_verified"):
            self.assertIs(result[key], False, key)

    def test_no_operational_transport_imports_or_registration(self):
        tree = ast.parse((ROOT / "ops/backup_scheduler.py").read_text(encoding="utf-8"))
        imports = {n.names[0].name.split(".")[0] for n in ast.walk(tree) if isinstance(n, ast.Import)}
        self.assertFalse(imports & {"subprocess", "socket", "urllib", "requests"})
        self.assertFalse((ROOT / ".github/workflows/backup-scheduler.yaml").exists())

class LaunchdTests(unittest.TestCase):
    def test_disabled_calendar_and_no_retry(self):
        plist = plistlib.loads(q.launchd_template(schedule()))
        self.assertEqual({"Hour": 2, "Minute": 30}, plist["StartCalendarInterval"])
        self.assertIs(plist["Disabled"], True)
        self.assertIs(plist["KeepAlive"], False)
        self.assertIs(plist["RunAtLoad"], False)
        self.assertNotIn("EnvironmentVariables", plist)
        self.assertNotIn("UserName", plist)
        self.assertEqual("/dev/null", plist["StandardErrorPath"])
        self.assertEqual("--scheduled-request", plist["ProgramArguments"][-1])

    def test_xml_escaping_keeps_argument_boundaries(self):
        value = schedule(working_directory="/opt/ax&review")
        self.assertEqual(value["working_directory"],
                         plistlib.loads(q.launchd_template(value))["WorkingDirectory"])

    def test_output_bytes_no_registration(self):
        with patch.object(q, "operational_request") as execution:
            data = q.launchd_template(schedule())
        execution.assert_not_called()
        self.assertTrue(data.startswith(b"<?xml"))

def invalid_request_test(updates):
    def test(self):
        result = q.simulate(request(**updates), registry=q.RunRegistry())
        self.assertFalse(result["simulated_success"])
        self.assertFalse(result["operational_execution"])
        self.assertTrue(result["failures"])
    return test

for name, value in {
    "timezone_missing": {"timezone": None}, "timezone_wrong": {"timezone": "UTC"},
    "policy_unapproved": {"policy_approved": False}, "policy_bool": {"policy_approved": 1},
    "id_short": {"run_id": "short"}, "id_bad_date": {"run_id": RUN.replace("20261125", "20260230")},
    "time_naive": {"requested_at": "2026-11-25T02:30:00"}, "time_bad": {"requested_at": "private"},
    "trigger_wrong": {"trigger": "retry"}, "budget_bool": {"overall_seconds": True},
    "budget_zero": {"overall_seconds": 0}, "budget_nan": {"overall_seconds": float("nan")},
    "budget_inf": {"overall_seconds": float("inf")}, "budget_large": {"overall_seconds": 3601},
}.items():
    setattr(SchedulerTests, "test_invalid_"+name, invalid_request_test(value))

def invalid_schedule_test(updates):
    def test(self):
        with self.assertRaises(q.SchedulerError):
            q.launchd_template(schedule(**updates))
    return test

for name, value in {
    "hour": {"hour": 3}, "minute": {"minute": 0}, "bool_hour": {"hour": True},
    "timezone": {"timezone": "UTC"}, "account_missing": {"account": ""},
    "root": {"account": "root"}, "python_relative": {"python": "python3"},
    "traversal": {"working_directory": "/opt/../private"},
    "double_slash": {"output_directory": "//remote/share"},
    "control": {"output_directory": "/opt/line\nsecret"},
    "script": {"script": "/opt/ax/other.py"},
}.items():
    setattr(LaunchdTests, "test_invalid_"+name, invalid_schedule_test(value))

def service_failure_test(stage, code):
    def test(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors[stage] = code
        result = self.execute(runtime=runtime)
        self.assert_failed(result, code)
        self.assertNotIn("publication", result["stages"])
    return test

for stage, code in (("stop", "API_STOP_FAILED"), ("drain", "SHUTDOWN_UNVERIFIED"),
                    ("capture", "DB_BACKUP_FAILED"), ("capture", "PDF_BACKUP_FAILED"),
                    ("restart", "API_RESTART_FAILED"), ("health", "API_HEALTHCHECK_FAILED")):
    setattr(SchedulerTests, "test_service_"+code.lower(), service_failure_test(stage, code))

def post_failure_test(stage):
    def test(self):
        post = q.SyntheticPostprocess()
        post.errors[stage] = True
        result = self.execute(postprocess=post)
        self.assert_failed(result, q.FAILURES[stage])
        self.assertEqual("service_recovered", result["service"]["phase"])
        self.assertEqual(1, post.calls.count(stage))
        self.assertEqual(stage, post.calls[-1])
    return test

for stage in q.POST:
    setattr(SchedulerTests, "test_post_failure_"+stage, post_failure_test(stage))


class FinalReviewTests(unittest.TestCase):
    execute = SchedulerTests.execute
    assert_failed = SchedulerTests.assert_failed

    def test_event_generation_failure_preserves_original(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors["capture"] = "DB_BACKUP_FAILED"
        with patch.object(q, "failure_event", side_effect=RuntimeError("private-event-secret")):
            result = self.execute(runtime=runtime)
        self.assertIn("DB_BACKUP_FAILED", [x["code"] for x in result["failures"]])
        self.assertIn("EVENT_GENERATION_FAILED", [x["code"] for x in result["failures"]])
        self.assertEqual("failed", result["status"])
        self.assertTrue(result["event_generation_failed"])
        self.assertEqual([], result["events"])
        self.assertNotIn("private-event-secret", q.render(result))

    def test_event_failure_preserves_backup_and_recovery_errors(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors.update(capture="DB_BACKUP_FAILED", restart="API_RESTART_FAILED")
        with patch.object(q, "failure_event", side_effect=ValueError("private")):
            result = self.execute(runtime=runtime)
        self.assertEqual({"DB_BACKUP_FAILED", "API_RESTART_FAILED", "EVENT_GENERATION_FAILED"},
                         {x["code"] for x in result["failures"]})

    def test_retention_completion_deadline_rechecked(self):
        runtime = q.s.SyntheticRuntime()
        original = q.r.plan
        def late(*args, **kwargs):
            result = original(*args, **kwargs)
            runtime.now += 60
            return result
        with patch.object(q.r, "plan", side_effect=late):
            result = self.execute(runtime=runtime)
        self.assert_failed(result, "BACKUP_TIMEOUT")

    def test_retention_time_reversal_rejected(self):
        runtime = q.s.SyntheticRuntime()
        original = q.r.plan
        def reverse(*args, **kwargs):
            result = original(*args, **kwargs)
            runtime.now -= 1
            return result
        with patch.object(q.r, "plan", side_effect=reverse):
            result = self.execute(runtime=runtime)
        self.assert_failed(result, "TIME_INVALID")

    def test_cancellation_during_health_prevents_postprocessing(self):
        runtime, post = q.s.SyntheticRuntime(), q.SyntheticPostprocess()
        original = runtime.step
        def cancel(stage, **kwargs):
            if stage == "health":
                q.b.CURRENT_CANCEL.get().request(None, None)
            original(stage, **kwargs)
        with patch.object(runtime, "step", side_effect=cancel):
            result = self.execute(runtime=runtime, postprocess=post)
        self.assert_failed(result, "BACKUP_CANCELLED")
        self.assertEqual([], post.calls)
        self.assertEqual("service_recovered", result["service"]["phase"])

    def test_used_postprocessor_rejected_before_stop(self):
        post = q.SyntheticPostprocess()
        post.calls = ["publication"]
        runtime = q.s.SyntheticRuntime()
        result = self.execute(runtime=runtime, postprocess=post)
        self.assert_failed(result, "SIMULATION_REUSED")
        self.assertEqual([], runtime.events)

    def test_used_runtime_rejected_before_stop(self):
        runtime = q.s.SyntheticRuntime()
        runtime.events = ["preflight"]
        result = self.execute(runtime=runtime)
        self.assert_failed(result, "SIMULATION_REUSED")
        self.assertEqual(["preflight"], runtime.events)

    def test_release_interrupt_recorded_without_hiding_backup_error(self):
        registry = q.RunRegistry()
        runtime = q.s.SyntheticRuntime()
        runtime.errors["capture"] = "PDF_BACKUP_FAILED"
        with patch.object(registry, "release", side_effect=KeyboardInterrupt()):
            result = self.execute(runtime=runtime, registry=registry)
        self.assertIn("PDF_BACKUP_FAILED", [x["code"] for x in result["failures"]])
        self.assertIn("RUN_OWNERSHIP_UNKNOWN", [x["code"] for x in result["failures"]])
        self.assertIsNotNone(registry.active)
        self.assertFalse(result["simulated_success"])

    def test_render_rejects_operational_flag_forgery(self):
        result = self.execute()
        result["external_verified"] = True
        with self.assertRaises(q.SchedulerError):
            q.render(result)

    def test_render_rejects_nested_private_payload(self):
        result = self.execute()
        result["service"]["private"] = "/private/token-value"
        with self.assertRaises(q.SchedulerError):
            q.render(result)

    def test_render_rejects_success_after_failure(self):
        result = q.operational_request()
        result.update(scope="synthetic_only", status="simulated_complete", exit_code=0,
                      simulated_success=True)
        with self.assertRaises(q.SchedulerError):
            q.render(result)

    def test_invalid_event_container_types_are_fixed_errors(self):
        for stage, code in (([], "UNKNOWN"), ("capture", {})):
            with self.subTest(stage=stage), self.assertRaises(q.SchedulerError):
                q.failure_event(RUN, request()["requested_at"], stage, code, "not_required")

    def test_impossible_event_run_date_rejected(self):
        with self.assertRaises(q.SchedulerError):
            q.failure_event(RUN.replace("20261125", "20260230"),
                            request()["requested_at"], "capture", "UNKNOWN", "not_required")

    def test_plist_rejects_tab_control_character(self):
        with self.assertRaises(q.SchedulerError):
            q.launchd_template(schedule(working_directory="/opt/tab\tsecret"))

    def test_different_registries_are_explicitly_independent(self):
        one, two = q.RunRegistry(), q.RunRegistry()
        one.acquire(RUN, OWNER)
        two.acquire(RUN, OWNER)
        self.assertEqual(one.active, two.active)
        one.release(RUN, OWNER)
        self.assertIsNotNone(two.active)

    def test_other_run_same_registry_blocked(self):
        registry = q.RunRegistry()
        registry.acquire(RUN, OWNER)
        with self.assertRaisesRegex(q.SchedulerError, "BACKUP_ALREADY_RUNNING"):
            registry.acquire(RUN.replace("a"*32, "b"*32), OWNER)
        self.assertEqual((RUN, OWNER), registry.active)

    def test_double_release_rejected(self):
        registry = q.RunRegistry()
        registry.acquire(RUN, OWNER)
        registry.release(RUN, OWNER)
        with self.assertRaisesRegex(q.SchedulerError, "RUN_OWNERSHIP_UNKNOWN"):
            registry.release(RUN, OWNER)

    def test_last_registry_slot_and_overflow(self):
        registry = q.RunRegistry()
        registry.used = {"fixture-"+str(i) for i in range(1023)}
        registry.acquire(RUN, OWNER)
        registry.release(RUN, OWNER)
        self.assertEqual(1024, len(registry.used))
        with self.assertRaisesRegex(q.SchedulerError, "RUN_STATE_FULL"):
            registry.acquire(RUN.replace("a"*32, "b"*32), OWNER)

    def test_failure_just_after_admission_releases_owned_run(self):
        registry = q.RunRegistry()
        with patch.object(q.s, "synthetic_controller", side_effect=RuntimeError("private")):
            result = self.execute(registry=registry)
        self.assertIsNone(registry.active)
        self.assertIn(RUN, registry.used)
        self.assert_failed(result, "UNKNOWN")

    def test_postfailure_cannot_resume_existing_processor(self):
        post = q.SyntheticPostprocess()
        post.errors["compression"] = True
        self.execute(postprocess=post)
        runtime = q.s.SyntheticRuntime()
        result = self.execute(runtime=runtime, postprocess=post)
        self.assert_failed(result, "SIMULATION_REUSED")
        self.assertEqual([], runtime.events)

    def test_previous_retention_result_cannot_replace_inputs(self):
        old = self.execute()["retention"]
        result = self.execute(retention_input=old)
        self.assert_failed(result, "RETENTION_POLICY_UNCONFIRMED")

    def test_false_source_flags_stay_false_for_every_post_stage(self):
        for stage in q.POST:
            post = q.SyntheticPostprocess()
            post.errors[stage] = True
            result = self.execute(postprocess=post)
            for key in ("operational_execution", "local_complete", "consistency_verified",
                        "external_verified", "restore_verified", "publication_authorized"):
                self.assertIs(result[key], False)

    def test_public_controller_object_refused_as_runtime(self):
        controller = q.s.synthetic_controller(q.s.SyntheticRuntime())
        self.assert_failed(self.execute(runtime=controller), "INPUT_INVALID")

    def test_event_input_boundaries_different_stage_code(self):
        first = q.failure_event(RUN, request()["requested_at"], "capture", "UNKNOWN", "recovered")
        second = q.failure_event(RUN, request()["requested_at"], "drain", "UNKNOWN", "recovered")
        self.assertNotEqual(first["event_id"], second["event_id"])

    def test_launchd_spaces_and_xml_symbols_are_arguments(self):
        value = schedule(python="/opt/my runtime/python3", working_directory="/opt/a & b")
        plist = plistlib.loads(q.launchd_template(value))
        self.assertEqual(value["python"], plist["ProgramArguments"][0])
        self.assertEqual(value["working_directory"], plist["WorkingDirectory"])

    def test_stop_response_loss_uses_receipt_and_single_recovery(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors["stop"] = "response_lost"
        result = self.execute(runtime=runtime)
        self.assertNotIn("publication", result["stages"])
        self.assertEqual(1, runtime.events.count("stop"))
        self.assertLessEqual(runtime.events.count("restart"), 1)
        self.assertFalse(result["simulated_success"])

    def test_unknown_receipt_never_restarts_foreign_service(self):
        runtime = q.s.SyntheticRuntime()
        original = runtime.step
        def foreign_owner(stage, **kwargs):
            original(stage, **kwargs)
            if stage == "stop":
                runtime.stop_owner = ("f"*64, RUN)
        with patch.object(runtime, "step", side_effect=foreign_owner):
            result = self.execute(runtime=runtime)
        self.assertFalse(result["simulated_success"])
        self.assertNotIn("publication", result["stages"])
        self.assertNotIn("restart", runtime.events)

    def test_deadline_exact_boundary_stops_postprocessing(self):
        runtime = q.s.SyntheticRuntime()
        post = q.SyntheticPostprocess()
        post.durations["publication"] = 60
        result = self.execute(runtime=runtime, postprocess=post)
        self.assert_failed(result, "BACKUP_TIMEOUT")
        self.assertEqual(["publication"], post.calls)

    def test_deadline_below_boundary_remains_allowed(self):
        post = q.SyntheticPostprocess()
        post.durations["publication"] = 59
        self.assertTrue(self.execute(postprocess=post)["simulated_success"])

    def test_receipt_loss_with_valid_claim_reconciles_recovery(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors["stop"] = "receipt_lost"
        result = self.execute(runtime=runtime)
        self.assertFalse(result["simulated_success"])
        self.assertEqual("service_recovered", result["service"]["phase"])
        self.assertEqual(1, runtime.events.count("restart"))
        self.assertNotIn("publication", result["stages"])

    def test_future_retention_observation_rejected(self):
        data = retention()
        data["now"] = "2026-11-26T00:00:00+00:00"
        self.assert_failed(self.execute(retention_input=data), "RETENTION_TIME_MISMATCH")

    def test_old_retention_observation_rejected(self):
        data = retention()
        data["now"] = "2026-11-23T00:00:00+00:00"
        self.assert_failed(self.execute(retention_input=data), "RETENTION_TIME_MISMATCH")

    def test_bad_nested_event_type_is_fixed_error(self):
        result = self.execute()
        result["events"] = [{"stage": [], "code": "UNKNOWN", "service_recovery": "recovered"}]
        with self.assertRaises(q.SchedulerError):
            q.render(result)

    def test_registry_impossible_run_date_rejected(self):
        with self.assertRaises(q.SchedulerError):
            q.RunRegistry().acquire(RUN.replace("20261125", "20260230"), OWNER)


    def test_malformed_generated_event_is_not_confirmed(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors["capture"] = "DB_BACKUP_FAILED"
        with patch.object(q, "failure_event", return_value=None):
            result = self.execute(runtime=runtime)
        self.assertTrue(result["event_generation_failed"])
        self.assertEqual([], result["events"])
        self.assertIn("DB_BACKUP_FAILED", [x["code"] for x in result["failures"]])

    def test_forged_generated_delivery_flag_is_refused(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors["capture"] = "DB_BACKUP_FAILED"
        original = q.failure_event
        def forged(*args):
            result = original(*args)
            result["delivery_verified"] = True
            return result
        with patch.object(q, "failure_event", side_effect=forged):
            result = self.execute(runtime=runtime)
        self.assertTrue(result["event_generation_failed"])
        self.assertEqual([], result["events"])



    def test_direct_postprocessor_refuses_skipped_stage(self):
        post = q.SyntheticPostprocess()
        with self.assertRaises(q.SchedulerError):
            post.step("encryption", q.s.SyntheticRuntime())

    def test_direct_postprocessor_failure_is_terminal(self):
        post, runtime = q.SyntheticPostprocess(), q.s.SyntheticRuntime()
        post.step("publication", runtime)
        post.errors["compression"] = True
        with self.assertRaises(q.SchedulerError):
            post.step("compression", runtime)
        post.errors.clear()
        with self.assertRaises(q.SchedulerError):
            post.step("encryption", runtime)

    def test_invalid_post_stage_cannot_restart_sequence(self):
        post, runtime = q.SyntheticPostprocess(), q.s.SyntheticRuntime()
        with self.assertRaises(q.SchedulerError):
            post.step("retention", runtime)
        with self.assertRaises(q.SchedulerError):
            post.step("publication", runtime)



    def test_render_rejects_duplicate_failure_event(self):
        runtime = q.s.SyntheticRuntime()
        runtime.errors["capture"] = "DB_BACKUP_FAILED"
        result = self.execute(runtime=runtime)
        result["events"].append(copy.deepcopy(result["events"][0]))
        with self.assertRaises(q.SchedulerError):
            q.render(result)



    def test_empty_wrong_trace_types_are_safe_input_errors(self):
        for value in (None, {}):
            runtime = q.s.SyntheticRuntime()
            runtime.events = value
            with self.subTest(value=value):
                result = self.execute(runtime=runtime)
                self.assert_failed(result, "INPUT_INVALID")
                self.assertEqual([], result["stages"])


    def test_malformed_runtime_proofs_still_return_safe_failure(self):
        runtime = q.s.SyntheticRuntime()
        runtime.proofs = None
        result = self.execute(runtime=runtime)
        self.assertFalse(result["simulated_success"])
        self.assertNotIn("NoneType", q.render(result))



class OverallDeadlineTests(unittest.TestCase):
    assert_failed = SchedulerTests.assert_failed

    def execute(self, *, requested=60, overall=60, runtime=None, post=None, **kwargs):
        return q.simulate(
            request(overall_seconds=requested), runtime=runtime,
            postprocess=post, registry=kwargs.pop("registry", q.RunRegistry()),
            budgets=kwargs.pop("budgets", dict(q.s.DEFAULT_BUDGETS, overall=overall)),
            retention_input=kwargs.pop("retention_input", retention()), **kwargs)

    def timeout(self, result, stage):
        self.assert_failed(result, "BACKUP_TIMEOUT")
        self.assertIn({"stage": stage, "code": "BACKUP_TIMEOUT"}, result["failures"])
        decoded = json.loads(q.render(result))
        self.assertEqual(("failed", 1, False),
                         (decoded["status"], decoded["exit_code"], decoded["simulated_success"]))
        self.assertFalse(decoded["operational_execution"])
        self.assertFalse(decoded["notification_sent"])
        self.assertFalse(decoded["delivery_verified"])
        self.assertEqual(len(decoded["events"]), len({e["event_id"] for e in decoded["events"]}))

    def test_service_sixty_request_one_twenty_elapsed_sixty_one(self):
        post = q.SyntheticPostprocess()
        post.durations["publication"] = 61
        self.timeout(self.execute(requested=120, post=post), "publication")
        self.assertEqual(["publication"], post.calls)

    def test_service_five_request_sixty_elapsed_six(self):
        post = q.SyntheticPostprocess()
        post.durations["publication"] = 6
        self.timeout(self.execute(overall=5, post=post), "publication")
        self.assertEqual(["publication"], post.calls)

    def test_original_request_one_twenty_elapsed_one_twenty_one(self):
        post = q.SyntheticPostprocess()
        post.durations["publication"] = 121
        self.timeout(self.execute(requested=120, post=post), "publication")

    def test_original_request_three_elapsed_four(self):
        post = q.SyntheticPostprocess()
        post.durations["publication"] = 4
        self.timeout(self.execute(requested=3, post=post), "publication")

    def test_smaller_service_exact_deadline_boundaries(self):
        for elapsed, allowed in ((4.999, True), (5, False), (5.001, False)):
            with self.subTest(elapsed=elapsed):
                post = q.SyntheticPostprocess()
                post.durations["publication"] = elapsed
                result = self.execute(overall=5, post=post)
                if allowed:
                    self.assertTrue(result["simulated_success"], result)
                else:
                    self.timeout(result, "publication")

    def test_smaller_request_exact_deadline_boundaries(self):
        for elapsed, allowed in ((4.999, True), (5, False), (5.001, False)):
            with self.subTest(elapsed=elapsed):
                post = q.SyntheticPostprocess()
                post.durations["publication"] = elapsed
                result = self.execute(requested=5, post=post)
                if allowed:
                    self.assertTrue(result["simulated_success"], result)
                else:
                    self.timeout(result, "publication")

    def test_equal_budgets_exact_deadline_boundaries(self):
        for elapsed, allowed in ((4.999, True), (5, False), (5.001, False)):
            with self.subTest(elapsed=elapsed):
                post = q.SyntheticPostprocess()
                post.durations["publication"] = elapsed
                result = self.execute(requested=5, overall=5, post=post)
                self.assertEqual(allowed, result["simulated_success"], result)

    def test_service_and_postprocessing_time_are_accumulated(self):
        runtime, post = q.s.SyntheticRuntime(), q.SyntheticPostprocess()
        runtime.durations.update(preflight=1, stop=1, drain=1, capture=1, restart=1, health=1)
        post.durations["publication"] = 5
        result = self.execute(overall=10, runtime=runtime, post=post)
        self.timeout(result, "publication")
        self.assertEqual(11, result["total_seconds"])
        self.assertEqual(5, result["api_downtime_seconds"])

    def test_recovery_consumes_elapsed_time_before_publication(self):
        runtime, post = q.s.SyntheticRuntime(), q.SyntheticPostprocess()
        runtime.durations.update(restart=3, health=3)
        result = self.execute(overall=5, runtime=runtime, post=post)
        self.timeout(result, "publication")
        self.assertEqual("service_recovered", result["service"]["phase"])
        self.assertEqual([], post.calls)

    def test_each_post_stage_uses_same_deadline_without_reset(self):
        for target in q.POST:
            with self.subTest(stage=target):
                post = q.SyntheticPostprocess()
                post.durations.update({stage: 0.5 for stage in q.POST})
                post.durations[target] = 5
                result = self.execute(overall=5, post=post)
                self.timeout(result, target)
                self.assertEqual(target, post.calls[-1])
                self.assertNotIn("retention", result["stages"])

    def test_retention_evaluation_cannot_exceed_smaller_service_budget(self):
        runtime = q.s.SyntheticRuntime()
        original = q.r.plan
        def evaluate(*args, **kwargs):
            result = original(*args, **kwargs)
            runtime.now += 5
            return result
        with patch.object(q.r, "plan", side_effect=evaluate):
            result = self.execute(overall=5, runtime=runtime)
        self.timeout(result, "retention")
        self.assertIsNone(result["retention"])

    def test_timeout_after_stop_still_recovers_with_independent_budget(self):
        for stage in ("stop", "drain", "capture"):
            with self.subTest(stage=stage):
                runtime, post = q.s.SyntheticRuntime(), q.SyntheticPostprocess()
                runtime.durations[stage] = 2
                runtime.durations.update(restart=1, health=1)
                result = self.execute(overall=1, runtime=runtime, post=post)
                self.timeout(result, stage)
                self.assertEqual(["restart", "health"], runtime.events[-2:])
                self.assertEqual("service_recovered", result["service"]["phase"])
                self.assertEqual([], post.calls)

    def test_preflight_timeout_preserves_actual_stage_without_stop(self):
        runtime, post = q.s.SyntheticRuntime(), q.SyntheticPostprocess()
        runtime.durations["preflight"] = 2
        result = self.execute(overall=1, runtime=runtime, post=post)
        self.timeout(result, "preflight")
        self.assertEqual(["preflight"], runtime.events)
        self.assertEqual([], post.calls)

    def test_timeout_and_recovery_budget_failure_are_both_preserved(self):
        runtime = q.s.SyntheticRuntime()
        runtime.durations.update(capture=2, restart=2)
        limits = dict(q.s.DEFAULT_BUDGETS, overall=1, recovery=1)
        result = self.execute(runtime=runtime, budgets=limits)
        self.assert_failed(result, "BACKUP_TIMEOUT")
        self.assertIsNotNone(result["service"]["recovery_error"])
        self.assertEqual(2, len(result["failures"]))
        self.assertNotIn("publication", result["stages"])

    def test_invalid_service_budgets_rejected_before_minimum(self):
        for value in (True, float("nan"), float("inf"), -1, 0, 3601):
            with self.subTest(value=value):
                runtime = q.s.SyntheticRuntime()
                result = self.execute(runtime=runtime, budgets=dict(q.s.DEFAULT_BUDGETS, overall=value))
                self.assert_failed(result, "TIME_INVALID")
                self.assertEqual([], runtime.events)

    def test_negative_request_is_rejected_before_service_work(self):
        runtime = q.s.SyntheticRuntime()
        result = self.execute(requested=-1, runtime=runtime)
        self.assertEqual(("failed", 1, False),
                         (result["status"], result["exit_code"], result["simulated_success"]))
        self.assertEqual([{"stage": "preflight", "code": "INPUT_INVALID"}], result["failures"])
        self.assertEqual([], result["events"])
        self.assertEqual([], runtime.events)

    def test_time_reversal_in_postprocessing_is_not_timeout_or_success(self):
        runtime, post = q.s.SyntheticRuntime(), q.SyntheticPostprocess()
        original = post.step
        def reverse(stage, clock):
            original(stage, clock)
            clock.now -= 1
        with patch.object(post, "step", side_effect=reverse):
            result = self.execute(overall=5, runtime=runtime, post=post)
        self.assert_failed(result, "TIME_INVALID")
        self.assertEqual(["publication"], post.calls)

    def test_origin_is_existing_controller_begin_not_later_factory_return(self):
        runtime, post = q.s.SyntheticRuntime(), q.SyntheticPostprocess()
        original = q.s.synthetic_controller
        def delayed_factory(*args, **kwargs):
            controller = original(*args, **kwargs)
            runtime.now += 1
            return controller
        post.durations["publication"] = 4
        with patch.object(q.s, "synthetic_controller", side_effect=delayed_factory):
            result = self.execute(overall=5, runtime=runtime, post=post)
        self.timeout(result, "publication")
        self.assertEqual(5, result["total_seconds"])

    def test_timeout_survives_release_and_event_generation_failures(self):
        post, registry = q.SyntheticPostprocess(), q.RunRegistry()
        post.durations["publication"] = 6
        with patch.object(registry, "release", side_effect=RuntimeError("private")), \
                patch.object(q, "failure_event", side_effect=ValueError("private")):
            result = self.execute(overall=5, post=post, registry=registry)
        self.assertEqual({"BACKUP_TIMEOUT", "RUN_OWNERSHIP_UNKNOWN", "EVENT_GENERATION_FAILED"},
                         {item["code"] for item in result["failures"]})
        self.assertTrue(result["event_generation_failed"])
        self.assertEqual([], result["events"])
        self.assertEqual("failed", json.loads(q.render(result))["status"])

    def test_final_success_rechecks_deadline_after_scratch_cleanup(self):
        runtime = q.s.SyntheticRuntime()
        original = q.tempfile.TemporaryDirectory
        @contextlib.contextmanager
        def cleanup(**kwargs):
            with original(**kwargs) as root:
                yield root
            runtime.now += 5
        with patch.object(q.tempfile, "TemporaryDirectory", side_effect=cleanup):
            result = self.execute(overall=5, runtime=runtime)
        self.timeout(result, "retention")
        self.assertIsNotNone(result["retention"])
        self.assertFalse(result["simulated_success"])

    def test_scratch_cleanup_failure_cannot_leave_success_flags(self):
        original = q.tempfile.TemporaryDirectory
        @contextlib.contextmanager
        def cleanup(**kwargs):
            with original(**kwargs) as root:
                yield root
            raise OSError("private-cleanup")
        with patch.object(q.tempfile, "TemporaryDirectory", side_effect=cleanup):
            result = self.execute()
        self.assertEqual(("failed", 1, False),
                         (result["status"], result["exit_code"], result["simulated_success"]))
        self.assertNotIn("private-cleanup", q.render(result))

    def test_render_rejects_impossible_success_timing_without_new_schema(self):
        result = self.execute()
        for updates in ({"total_seconds": None}, {"api_downtime_seconds": None},
                        {"total_seconds": 1, "api_downtime_seconds": 2}):
            with self.subTest(updates=updates):
                invalid = {**result, **updates}
                with self.assertRaises(q.SchedulerError):
                    q.render(invalid)


if __name__ == "__main__":
    unittest.main()

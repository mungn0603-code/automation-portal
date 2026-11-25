"""Synthetic capacities, state and disposable directories only; no services or senders."""
import ast
import contextlib
import copy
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
spec = importlib.util.spec_from_file_location("disk_monitor", ROOT / "ops/disk_monitor.py")
dm = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = dm
spec.loader.exec_module(dm)
NORMAL = {"total_bytes": 1000, "used_bytes": 100, "free_bytes": 900}
POLICY = {"warning_used_percent": 80, "critical_used_percent": 90,
          "warning_free_bytes": 200, "critical_free_bytes": 100}
BASE = "C:/approved-test" if os.name == "nt" else "/approved-test"


def config(**updates):
    value = {"schema_version": 1, "monitor_id": "demo", "reminder_seconds": 60,
             "targets": {"db": {"path": BASE + "/db", "thresholds": dict(POLICY)},
                         "pdf": {"enabled": False, "required": False},
                         "backup": {"enabled": False, "required": False}}}
    value.update(updates)
    return value


class FakeAdapter:
    def __init__(self, raw=None, identity=("synthetic-device", "synthetic-fsid")):
        self.raw, self.identity = dict(NORMAL) if raw is None else raw, identity
        self.calls = []
        self.error = None

    def measure(self, path, budget):
        self.calls.append(path)
        budget.check()
        if self.error:
            raise self.error
        return copy.deepcopy(self.raw), self.identity


def run(raw=None, old=None, now=1000, cfg=None, identity=("synthetic-device", "synthetic-fsid"),
        error=None, **kwargs):
    adapter = FakeAdapter(raw, identity)
    adapter.error = error
    return dm.monitor(cfg or config(), old=old, execute=True, adapter=adapter, now=now, **kwargs)


class CapacityTests(unittest.TestCase):
    def test_normal(self):
        self.assertEqual("normal", dm.capacity(NORMAL, POLICY)["status"])

    def test_warning_usage_equal(self):
        self.assertEqual("warning", dm.capacity({"total_bytes": 1000, "used_bytes": 800, "free_bytes": 200}, POLICY)["status"])

    def test_critical_usage_equal(self):
        self.assertEqual("critical", dm.capacity({"total_bytes": 1000, "used_bytes": 900, "free_bytes": 100}, POLICY)["status"])

    def test_warning_free_equal(self):
        self.assertEqual("warning", dm.capacity({"total_bytes": 1000, "used_bytes": 100, "free_bytes": 200}, POLICY)["status"])

    def test_critical_free_equal(self):
        self.assertEqual("critical", dm.capacity({"total_bytes": 1000, "used_bytes": 100, "free_bytes": 100}, POLICY)["status"])

    def test_zero_available_is_critical(self):
        self.assertEqual("critical", dm.capacity({"total_bytes": 1000, "used_bytes": 100, "free_bytes": 0}, POLICY)["status"])

    def test_reserved_blocks_not_used(self):
        value = dm.capacity({"total_bytes": 1000, "used_bytes": 100, "free_bytes": 500}, POLICY)
        self.assertEqual(10, value["used_percent"])
        self.assertEqual("normal", value["status"])

    def test_usage_only(self):
        policy = {**POLICY, "warning_free_bytes": None, "critical_free_bytes": None}
        self.assertEqual("normal", dm.capacity({"total_bytes": 1000, "used_bytes": 1, "free_bytes": 0}, policy)["status"])

    def test_free_only(self):
        policy = {**POLICY, "warning_used_percent": None, "critical_used_percent": None}
        self.assertEqual("critical", dm.capacity({"total_bytes": 1000, "used_bytes": 1, "free_bytes": 0}, policy)["status"])

    def test_invalid_capacities(self):
        for raw in ({}, {**NORMAL, "total_bytes": 0}, {**NORMAL, "free_bytes": -1},
                    {**NORMAL, "total_bytes": 10**100}, {**NORMAL, "free_bytes": 1001},
                    {**NORMAL, "used_bytes": 1001}, {**NORMAL, "free_bytes": True},
                    {**NORMAL, "used_bytes": float("nan")}, {**NORMAL, "used_bytes": float("inf")},
                    {**NORMAL, "free_bytes": "900"}, {**NORMAL, "free_bytes": 999}):
            with self.subTest(raw=raw), self.assertRaises(dm.MonitorError):
                dm.capacity(raw, POLICY)

    def test_invalid_thresholds(self):
        for value in (-1, 101, float("nan"), float("inf"), True, "80", 10**1000):
            with self.subTest(value=str(value)[:20]), self.assertRaises(dm.MonitorError):
                dm.thresholds({**POLICY, "warning_used_percent": value})

    def test_threshold_order(self):
        for policy in ({**POLICY, "critical_used_percent": 70},
                       {**POLICY, "warning_used_percent": 90},
                       {**POLICY, "critical_free_bytes": 300},
                       {**POLICY, "critical_free_bytes": 200},
                       {**POLICY, "warning_free_bytes": None},
                       {**POLICY, "critical_free_bytes": dm.MAX_INT+1}):
            with self.subTest(policy=policy), self.assertRaises(dm.MonitorError):
                dm.thresholds(policy)

    def test_no_implicit_thresholds(self):
        with self.assertRaises(dm.MonitorError):
            dm.thresholds(dict.fromkeys(dm.POLICY_KEYS))

    def test_missing_thresholds_unknown(self):
        cfg = config()
        cfg["targets"]["db"].pop("thresholds")
        self.assertEqual("unknown", run(cfg=cfg)["status"])


class MonitorTests(unittest.TestCase):
    def test_default_does_not_call_adapter(self):
        fake = FakeAdapter()
        report = dm.monitor(config(), execute=False, adapter=fake)
        self.assertEqual(("not_checked", 2), (report["status"], report["exit_code"]))
        self.assertEqual([], fake.calls)
        self.assertEqual([], report["events"])
        self.assertIsNone(report["next_state"])

    def test_missing_required_target_unknown(self):
        cfg = config()
        del cfg["targets"]["db"]
        self.assertEqual("unknown", run(cfg=cfg)["status"])

    def test_required_cannot_disable(self):
        cfg = config()
        cfg["targets"]["db"]["enabled"] = False
        with self.assertRaises(dm.MonitorError):
            dm.config_from(cfg)

    def test_optional_disabled_not_called(self):
        fake = FakeAdapter()
        report = dm.monitor(config(), execute=True, adapter=fake, now=1000)
        self.assertEqual(1, len(fake.calls))
        self.assertEqual("not_checked", report["targets"]["logs"]["status"])

    def test_all_disabled_unknown(self):
        cfg = config()
        cfg["targets"]["db"] = {"required": False, "enabled": False}
        self.assertEqual("unknown", run(cfg=cfg)["status"])

    def test_optional_enabled_failure_blocks_normal(self):
        cfg = config()
        cfg["targets"]["logs"] = {"required": False, "enabled": True}
        self.assertEqual("unknown", run(cfg=cfg)["status"])

    def test_critical_survives_unknown(self):
        cfg = config()
        cfg["targets"]["pdf"] = {"required": True, "enabled": True}
        report = run({"total_bytes": 1000, "used_bytes": 950, "free_bytes": 50}, cfg=cfg)
        self.assertEqual(("critical", 3), (report["status"], report["exit_code"]))
        self.assertEqual("unknown", report["targets"]["pdf"]["status"])

    def test_warning_survives_unknown(self):
        cfg = config()
        cfg["targets"]["logs"] = {"enabled": True}
        self.assertEqual("warning", run({"total_bytes": 1000, "used_bytes": 850, "free_bytes": 150}, cfg=cfg)["status"])

    def test_same_filesystem_no_sum(self):
        cfg = config()
        cfg["targets"]["pdf"] = {"path": BASE+"/pdf", "thresholds": POLICY}
        report = run(cfg=cfg)
        self.assertEqual(1, len(report["filesystem_groups"]))
        self.assertEqual(["db", "pdf"], report["filesystem_groups"][0]["target_ids"])
        self.assertIsNone(report["capacity_total_bytes"])
        self.assertFalse(report["filesystem_groups"][0]["physical_independence_verified"])

    def test_different_filesystems(self):
        cfg = config()
        cfg["targets"]["pdf"] = {"path": BASE+"/pdf", "thresholds": POLICY}
        class Different(FakeAdapter):
            def measure(self, path, budget):
                return NORMAL, ("device", str(path))
        report = dm.monitor(cfg, execute=True, adapter=Different(), now=1000)
        self.assertEqual(2, len(report["filesystem_groups"]))

    def test_identity_unknown_not_merged(self):
        cfg = config()
        cfg["targets"]["pdf"] = {"path": BASE+"/pdf", "thresholds": POLICY}
        report = run(cfg=cfg, identity=None)
        self.assertEqual([], report["filesystem_groups"])
        self.assertIsNone(report["targets"]["db"]["filesystem_id"])

    def test_docker_vm_not_substituted(self):
        cfg = config()
        cfg["targets"]["docker"] = {"path": BASE+"/docker", "thresholds": POLICY}
        report = run(cfg=cfg)
        self.assertEqual(["DOCKER_VM_UNVERIFIED"], report["targets"]["docker"]["reasons"])
        self.assertIsNone(report["targets"]["docker"]["capacity"])

    def test_errors_sanitized(self):
        for error in (PermissionError("secret /private/path"), OSError("secret"),
                      FileNotFoundError("secret"), dm.MonitorError("PATH_CHANGED")):
            with self.subTest(error=type(error)):
                report = run(error=error)
                self.assertEqual("unknown", report["status"])
                self.assertNotIn("secret", dm.render(report))
                self.assertNotIn("/private", dm.render(report))

    def test_deadline(self):
        ticks = iter([0, 100] + [100]*50)
        report = run(clock=lambda: next(ticks))
        self.assertEqual("unknown", report["status"])
        self.assertEqual(["DEADLINE"], report["targets"]["db"]["reasons"])

    def test_exit_codes(self):
        self.assertEqual({"normal": 0, "warning": 1, "critical": 3, "unknown": 2, "not_checked": 2}, dm.EXIT)

    def test_output_limit(self):
        report = run()
        report["reason"] = "x"*dm.MAX_OUTPUT
        with self.assertRaises(dm.MonitorError):
            dm.render(report)


class TransitionTests(unittest.TestCase):
    WARNING = {"total_bytes": 1000, "used_bytes": 850, "free_bytes": 150}
    CRITICAL = {"total_bytes": 1000, "used_bytes": 950, "free_bytes": 50}

    def kinds(self, report):
        return [event["kind"] for event in report["events"]]

    def test_first_warning(self):
        self.assertEqual(["initial_risk"], self.kinds(run(self.WARNING)))

    def test_first_critical(self):
        self.assertEqual(["initial_risk"], self.kinds(run(self.CRITICAL)))

    def test_same_state_suppressed(self):
        first = run(self.WARNING)
        self.assertEqual([], run(self.WARNING, old=first["next_state"], now=1059)["events"])

    def test_reminder_boundary(self):
        first = run(self.WARNING)
        self.assertEqual(["reminder"], self.kinds(run(self.WARNING, old=first["next_state"], now=1060)))

    def test_reminder_disabled(self):
        cfg = config(reminder_seconds=None)
        first = run(self.WARNING, cfg=cfg)
        self.assertEqual([], run(self.WARNING, cfg=cfg, old=first["next_state"], now=2000)["events"])

    def test_escalated(self):
        first = run(self.WARNING)
        self.assertEqual(["escalated"], self.kinds(run(self.CRITICAL, old=first["next_state"], now=1001)))

    def test_eased(self):
        first = run(self.CRITICAL)
        self.assertEqual(["eased"], self.kinds(run(self.WARNING, old=first["next_state"], now=1001)))

    def test_recovered_only_same_identity(self):
        first = run(self.CRITICAL)
        self.assertEqual(["recovered"], self.kinds(run(old=first["next_state"], now=1001)))

    def test_unknown_never_recovery(self):
        first = run(self.CRITICAL)
        failed = run(old=first["next_state"], now=1001, error=PermissionError())
        self.assertEqual(["inspection_failed"], self.kinds(failed))
        self.assertEqual(["recovered"], self.kinds(run(old=failed["next_state"], now=1002)))

    def test_unknown_resumes_risk(self):
        first = run(self.WARNING)
        failed = run(old=first["next_state"], now=1001, error=PermissionError())
        self.assertEqual(["risk_resumed"], self.kinds(run(self.WARNING, old=failed["next_state"], now=1002)))

    def test_unknown_resumes_normal_without_prior_risk(self):
        failed = run(error=PermissionError())
        self.assertEqual(["inspection_resumed"], self.kinds(run(old=failed["next_state"], now=1001)))

    def test_unknown_repetition_suppressed(self):
        first = run(error=PermissionError())
        self.assertEqual([], run(old=first["next_state"], now=1001, error=PermissionError())["events"])

    def test_unknown_identity_cannot_claim_recovery(self):
        first = run(self.WARNING, identity=None)
        second = run(old=first["next_state"], now=1001, identity=None)
        self.assertEqual(["inspection_failed"], self.kinds(second))
        self.assertEqual("unknown", second["status"])
        self.assertEqual("warning", next(iter(second["next_state"]["records"].values()))["last_risk"])
        self.assertNotIn("recovered", self.kinds(second))

    def test_different_volume_not_recovery(self):
        first = run(self.WARNING)
        self.assertEqual(["storage_changed"], self.kinds(run(old=first["next_state"], now=1001, identity=("other","fs"))))

    def test_state_roundtrip_restart(self):
        first = run(self.WARNING)
        saved = json.loads(json.dumps(first["next_state"]))
        self.assertEqual([], run(self.WARNING, old=saved, now=1001)["events"])

    def test_invalid_state_fail_closed(self):
        for old in ({}, [], {"schema_version": 2}):
            with self.subTest(old=old):
                report = run(old=old)
                self.assertEqual("unknown", report["status"])
                self.assertEqual([], report["events"])
                self.assertIsNone(report["next_state"])

    def test_corrupt_state_does_not_hide_critical(self):
        report = run(self.CRITICAL, old={})
        self.assertEqual("critical", report["status"])
        self.assertEqual("STATE_UNTRUSTED", report["reason"])

    def test_time_reversed(self):
        first = run(self.WARNING)
        report = run(old=first["next_state"], now=999)
        self.assertIsNone(report["next_state"])
        self.assertEqual([], report["events"])

    def test_config_change_reset_not_recovery(self):
        first = run(self.CRITICAL)
        cfg = config(reminder_seconds=120)
        report = run(cfg=cfg, old=first["next_state"], now=1001)
        self.assertEqual("config_changed_with_unresolved_risk", report["state_status"])
        self.assertNotIn("recovered", self.kinds(report))

    def test_path_change_reset(self):
        first = run(self.CRITICAL)
        cfg = config()
        cfg["targets"]["db"]["path"] = BASE+"/changed"
        self.assertEqual("config_changed_with_unresolved_risk", run(cfg=cfg, old=first["next_state"], now=1001)["state_status"])

    def test_no_delivery_claim_or_paths(self):
        report = run(self.WARNING)
        event = report["events"][0]
        self.assertFalse(event["delivery_verified"])
        self.assertFalse(report["notification_sent"])
        self.assertFalse(report["cleanup_executed"])
        self.assertNotIn(BASE, dm.render(report))
        self.assertEqual(64, len(event["event_id"]))

    def test_replay_same_inputs_same_event_id(self):
        first = run(self.WARNING)
        one = run(self.WARNING, old=first["next_state"], now=1060)
        two = run(self.WARNING, old=first["next_state"], now=1060)
        self.assertEqual(one["events"], two["events"])


class SafetyTests(unittest.TestCase):
    def test_invalid_paths_without_access(self):
        for value in ("../db", "relative", "//server/share", "\\\\server\\share", BASE+"/../db", "", 1):
            with self.subTest(value=value), self.assertRaises(dm.MonitorError):
                dm.local_path(value)

    def test_config_bounds(self):
        for update in ({"deadline_seconds": 0}, {"deadline_seconds": 61}, {"reminder_seconds": 1},
                       {"monitor_id": "../private"}, {"schema_version": True}, {"targets": {"unknown": {}}}):
            with self.subTest(update=update), self.assertRaises(dm.MonitorError):
                dm.config_from(config(**update))

    def test_reminder_must_be_explicit(self):
        cfg = config()
        del cfg["reminder_seconds"]
        with self.assertRaises(dm.MonitorError):
            dm.config_from(cfg)

    def test_json_bounds_and_duplicates(self):
        for raw in (b'{"a":1,"a":2}', b" "*32769, b"["*100+b"]"*100, b"NaN", b"\xff"):
            with self.subTest(raw=raw[:20]), self.assertRaises((ValueError, UnicodeError)):
                dm.json_value(raw)

    def test_no_network_process_or_delete_api(self):
        tree = ast.parse((ROOT/"ops/disk_monitor.py").read_text(encoding="utf-8"))
        imports = {n.names[0].name for n in ast.walk(tree) if isinstance(n, ast.Import)}
        self.assertFalse(imports & {"subprocess", "socket", "urllib", "requests"})
        calls = {n.func.attr for n in ast.walk(tree) if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute)}
        self.assertFalse(calls & {"unlink", "remove", "rmtree", "rename", "truncate", "scandir", "rglob",
                                  "mkdir", "chmod", "chown", "write_text", "write_bytes"})

    def test_unsupported_platform_refuses_before_open(self):
        with patch.object(dm.LocalCapacityAdapter, "supported", return_value=False), \
             patch.object(dm.os, "open") as opened, self.assertRaises(dm.MonitorError):
            dm.LocalCapacityAdapter().measure(BASE+"/db", dm.Budget(10))
        opened.assert_not_called()

    def test_real_disposable_directory_only(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)/"synthetic"
            path.mkdir()
            if dm.LocalCapacityAdapter.supported():
                raw, fs = dm.LocalCapacityAdapter().measure(str(path), dm.Budget(10))
                self.assertGreater(raw["total_bytes"], 0)
                self.assertEqual([], list(path.iterdir()))
            else:
                with self.assertRaisesRegex(dm.MonitorError, "PATH_GUARD_UNAVAILABLE"):
                    dm.LocalCapacityAdapter().measure(str(path), dm.Budget(10))

    def test_symlink_directory_refused(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            if dm.LocalCapacityAdapter.supported():
                (root/"real").mkdir()
                os.symlink(root/"real", root/"link")
                with self.assertRaises(dm.MonitorError):
                    dm.LocalCapacityAdapter().measure(str(root/"link"), dm.Budget(10))
            else:
                with self.assertRaises(dm.MonitorError):
                    dm.LocalCapacityAdapter().measure(str(root/"link"), dm.Budget(10))

    def test_missing_path(self):
        with tempfile.TemporaryDirectory() as folder:
            report = dm.monitor(config(targets={"db": {"path": str(Path(folder)/"absent"), "thresholds": POLICY},
                                                "pdf": {"required": False,"enabled":False},
                                                "backup": {"required": False,"enabled":False}}),
                                execute=True, now=1000)
            self.assertEqual("unknown", report["status"])

    def test_read_json_duplicate_and_bad_utf8(self):
        with tempfile.TemporaryDirectory() as folder:
            p = Path(folder)/"synthetic.json"
            for raw in (b'{"a":1,"a":2}', b"\xff"):
                p.write_bytes(raw)
                with self.assertRaises((ValueError, UnicodeError)):
                    dm.read_json(str(p))

    def test_cli_never_reads_state_or_measures_without_optin(self):
        with patch.object(dm, "read_json", return_value=config()) as reader, \
             patch.object(dm.LocalCapacityAdapter, "measure") as measure, \
             contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(2, dm.main(["--config", BASE+"/config.json", "--state", BASE+"/state.json"]))
        self.assertEqual(1, reader.call_count)
        measure.assert_not_called()
        self.assertEqual("not_checked", json.loads(output.getvalue())["status"])

    def test_cli_errors_no_input_echo(self):
        with contextlib.redirect_stdout(io.StringIO()) as out, contextlib.redirect_stderr(io.StringIO()) as err:
            self.assertEqual(2, dm.main(["--secret=synthetic-private-value"]))
        self.assertNotIn("synthetic-private-value", out.getvalue()+err.getvalue())
        self.assertEqual(set(dm.report_template()), set(json.loads(out.getvalue())))



class FinalBoundaryTests(unittest.TestCase):
    def test_state_version_mismatch(self):
        old = run()["next_state"]
        old["schema_version"] = 99
        self.assertEqual("invalid_or_time_reversed", run(old=old)["state_status"])

    def test_state_corrupt_record(self):
        old = run()["next_state"]
        next(iter(old["records"].values()))["counter"] = "bad"
        self.assertEqual([], run(old=old)["events"])

    def test_state_future_generated_time(self):
        old = run(TransitionTests.WARNING)["next_state"]
        next(iter(old["records"].values()))["last_generated_at"] = 1001
        self.assertIsNone(run(old=old)["next_state"])

    def test_untrusted_state_remains_warning(self):
        report = run(TransitionTests.WARNING, old={})
        self.assertEqual(("warning", 1), (report["status"], report["exit_code"]))

    def test_unknown_new_volume_not_false_recovery(self):
        first = run(TransitionTests.CRITICAL)
        failed = run(old=first["next_state"], now=1001, error=PermissionError())
        restored = run(old=failed["next_state"], now=1002, identity=("new", "volume"))
        self.assertEqual(["storage_changed"], [e["kind"] for e in restored["events"]])

    def test_same_filesystem_target_policies_remain_separate(self):
        cfg = config()
        cfg["targets"]["pdf"] = {"path": BASE+"/pdf", "thresholds": POLICY}
        report = run(TransitionTests.WARNING, cfg=cfg)
        self.assertEqual(1, len(report["filesystem_groups"]))
        self.assertEqual([["db"], ["pdf"]], sorted(e["target_ids"] for e in report["events"]))
        self.assertEqual(2, len(report["next_state"]["records"]))

    def test_data_and_kb_are_distinct_targets(self):
        cfg = config()
        cfg["targets"]["nlp_data"] = {"path": BASE+"/data", "thresholds": POLICY}
        cfg["targets"]["nlp_kb"] = {"path": BASE+"/kb", "thresholds": POLICY}
        self.assertEqual("normal", run(cfg=cfg)["targets"]["nlp_kb"]["status"])

    def test_timestamp_explicit(self):
        report = run(now=1234)
        self.assertEqual(1234, report["observed_at"])
        self.assertEqual(1234, report["targets"]["db"]["observed_at"])

    def test_missing_safety_api_blocks(self):
        with patch.object(dm.os, "supports_dir_fd", set()):
            self.assertFalse(dm.LocalCapacityAdapter.supported())

    def test_local_mount_identity_change_detected(self):
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder)/"mount"
            target.mkdir()
            adapter = dm.LocalCapacityAdapter()
            if adapter.supported():
                import types
                def value(fsid):
                    return types.SimpleNamespace(f_blocks=1000, f_bfree=900, f_bavail=800,
                                                 f_frsize=4096, f_fsid=fsid)
                with patch.object(dm.os, "fstatvfs", side_effect=[value(1), value(2)]):
                    with self.assertRaisesRegex(dm.MonitorError, "PATH_CHANGED"):
                        adapter.measure(str(target), dm.Budget(10))
            else:
                with self.assertRaisesRegex(dm.MonitorError, "PATH_GUARD_UNAVAILABLE"):
                    adapter.measure(str(target), dm.Budget(10))

    def test_local_file_target_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder)/"synthetic-file"
            target.write_text("synthetic", encoding="utf-8")
            with self.assertRaises((dm.MonitorError, OSError)):
                dm.LocalCapacityAdapter().measure(str(target), dm.Budget(10))

    def test_input_hardlink_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            original, linked = Path(folder)/"one.json", Path(folder)/"two.json"
            original.write_text("{}", encoding="utf-8")
            os.link(original, linked)
            with self.assertRaises(dm.MonitorError):
                dm.read_json(str(linked))

    def test_cli_missing_state_initial(self):
        with patch.object(dm, "read_json", side_effect=[config(), FileNotFoundError()]), \
             patch.object(dm, "LocalCapacityAdapter", return_value=FakeAdapter()), \
             contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(0, dm.main(["--config", BASE+"/c.json", "--state", BASE+"/s.json", "--inspect-local"]))
        self.assertEqual("missing_initial", json.loads(output.getvalue())["state_status"])

    def test_cli_corrupt_state_suppresses_events(self):
        with patch.object(dm, "read_json", side_effect=[config(), ValueError("private")]), \
             patch.object(dm, "LocalCapacityAdapter", return_value=FakeAdapter()), \
             contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(2, dm.main(["--config", BASE+"/c.json", "--state", BASE+"/s.json", "--inspect-local"]))
        report = json.loads(output.getvalue())
        self.assertEqual([], report["events"])
        self.assertNotIn("private", output.getvalue())

    def test_json_schema_roundtrip(self):
        report = run(TransitionTests.WARNING)
        self.assertEqual(report, json.loads(dm.render(report)))
        self.assertEqual(set(dm.report_template()), set(report))
        self.assertEqual(report["next_state"], dm.state_from(json.loads(json.dumps(report["next_state"]))))

    def test_state_restart_does_not_reset_reminder_clock(self):
        old = json.loads(json.dumps(run(TransitionTests.WARNING)["next_state"]))
        report = run(TransitionTests.WARNING, old=old, now=1050)
        later = run(TransitionTests.WARNING, old=report["next_state"], now=1060)
        self.assertEqual("reminder", later["events"][0]["kind"])

    def test_generated_event_is_not_delivery_ack(self):
        old = run(TransitionTests.WARNING)["next_state"]
        record = next(iter(old["records"].values()))
        self.assertEqual(1000, record["last_generated_at"])
        self.assertNotIn("sent_at", record)


    def test_owned_fds_close_even_after_one_close_error(self):
        with tempfile.TemporaryDirectory() as folder:
            target = Path(folder)/"synthetic"
            target.mkdir()
            if not dm.LocalCapacityAdapter.supported():
                with self.assertRaises(dm.MonitorError):
                    dm.LocalCapacityAdapter().measure(str(target), dm.Budget(10))
                return
            original, closed = dm.os.close, []
            def close(fd):
                original(fd)
                closed.append(fd)
                if len(closed) == 1:
                    raise OSError("synthetic close uncertainty")
            with patch.object(dm.os, "close", side_effect=close):
                with self.assertRaisesRegex(dm.MonitorError, "RESOURCE_CLOSE_FAILED"):
                    dm.LocalCapacityAdapter().measure(str(target), dm.Budget(10))
            self.assertEqual(len(target.parts), len(closed))


class ReviewRegressionTests(unittest.TestCase):
    def test_initial_severity_has_distinct_event_id(self):
        warning = run(TransitionTests.WARNING)["events"][0]
        critical = run(TransitionTests.CRITICAL)["events"][0]
        self.assertNotEqual(warning["event_id"], critical["event_id"])

    def test_volume_changes_preserve_sequence_at_same_second(self):
        first = run(TransitionTests.WARNING)
        second = run(old=first["next_state"], identity=("new", "one"))
        third = run(old=second["next_state"], identity=("new", "two"))
        self.assertNotEqual(second["events"][0]["event_id"], third["events"][0]["event_id"])
        self.assertEqual(3, next(iter(third["next_state"]["records"].values()))["counter"])
        replay = run(old=first["next_state"], identity=("new", "one"))
        self.assertEqual(second["events"], replay["events"])

    def test_truncated_same_config_state_refused(self):
        old = run()["next_state"]
        old["records"].clear()
        report = run(old=old)
        self.assertEqual("STATE_UNTRUSTED", report["reason"])
        self.assertIsNone(report["next_state"])
        self.assertEqual("unknown", report["status"])

    def test_extra_same_config_state_refused(self):
        old = run()["next_state"]
        old["records"]["f"*64] = copy.deepcopy(next(iter(old["records"].values())))
        self.assertEqual("STATE_UNTRUSTED", run(old=old)["reason"])

    def test_risky_state_without_generation_refused(self):
        old = run(TransitionTests.CRITICAL)["next_state"]
        row = next(iter(old["records"].values()))
        row.update(counter=0, last_generated_at=None)
        report = run(TransitionTests.CRITICAL, old=old)
        self.assertEqual("critical", report["status"])
        self.assertEqual("STATE_UNTRUSTED", report["reason"])
        self.assertEqual([], report["events"])

    def test_unknown_reminder_boundary_retains_last_risk(self):
        risk = run(TransitionTests.CRITICAL)
        failed = run(old=risk["next_state"], now=1001, error=PermissionError())
        before = run(old=failed["next_state"], now=1060, error=PermissionError())
        at = run(old=failed["next_state"], now=1061, error=PermissionError())
        self.assertEqual([], before["events"])
        self.assertEqual("inspection_failed_reminder", at["events"][0]["kind"])
        self.assertEqual("critical", at["events"][0]["last_confirmed_risk"])
        self.assertFalse(at["events"][0]["delivery_verified"])
        self.assertFalse(at["notification_sent"])

    def test_unknown_reminder_disabled(self):
        cfg = config(reminder_seconds=None)
        first = run(cfg=cfg, error=PermissionError())
        later = run(cfg=cfg, old=first["next_state"], now=100000, error=PermissionError())
        self.assertEqual([], later["events"])

    def test_large_ratio_below_full_not_critical(self):
        policy = {**POLICY, "warning_used_percent": 99, "critical_used_percent": 100,
                  "warning_free_bytes": None, "critical_free_bytes": None}
        report = dm.capacity({"total_bytes": dm.MAX_INT, "used_bytes": dm.MAX_INT-1, "free_bytes": 1}, policy)
        self.assertEqual("warning", report["status"])
        self.assertNotIn("CRITICAL_USAGE", report["reasons"])

    def test_decimal_threshold_exact_boundary(self):
        policy = {**POLICY, "warning_used_percent": 0.1, "critical_used_percent": 0.2,
                  "warning_free_bytes": None, "critical_free_bytes": None}
        self.assertEqual("warning", dm.capacity({"total_bytes": 1000, "used_bytes": 1, "free_bytes": 999}, policy)["status"])
        self.assertEqual("normal", dm.capacity({"total_bytes": 1001, "used_bytes": 1, "free_bytes": 1000}, policy)["status"])

    def test_rounded_display_does_not_decide(self):
        policy = {**POLICY, "warning_free_bytes": None, "critical_free_bytes": None}
        report = dm.capacity({"total_bytes": 1000000, "used_bytes": 799999, "free_bytes": 200001}, policy)
        self.assertEqual(80.0, report["used_percent"])
        self.assertEqual("normal", report["status"])

    def test_native_primitive_validation(self):
        from types import SimpleNamespace
        valid = dict(f_blocks=100, f_bfree=50, f_bavail=40, f_frsize=4096)
        dm.validate_statvfs(SimpleNamespace(**valid))
        for key, value in (("f_blocks", -100), ("f_frsize", -4096), ("f_frsize", 0),
                           ("f_frsize", True), ("f_blocks", True), ("f_bavail", -1),
                           ("f_bavail", 51), ("f_bfree", 101), ("f_blocks", dm.MAX_INT+1)):
            with self.subTest(key=key, value=value), self.assertRaises(dm.MonitorError):
                dm.validate_statvfs(SimpleNamespace(**{**valid, key: value}))

    def test_native_double_negative_rejected(self):
        from types import SimpleNamespace
        with self.assertRaisesRegex(dm.MonitorError, "DISK_INVALID"):
            dm.validate_statvfs(SimpleNamespace(f_blocks=-100, f_bfree=-50, f_bavail=-40, f_frsize=-4096))

    def test_native_adapter_validates_before_arithmetic(self):
        from types import SimpleNamespace
        with tempfile.TemporaryDirectory() as folder:
            if not dm.LocalCapacityAdapter.supported():
                with self.assertRaisesRegex(dm.MonitorError, "PATH_GUARD_UNAVAILABLE"):
                    dm.LocalCapacityAdapter().measure(folder, dm.Budget(10))
                return
            invalid = SimpleNamespace(f_blocks=-100, f_bfree=-50, f_bavail=-40, f_frsize=-4096, f_fsid=1)
            with patch.object(dm.os, "fstatvfs", return_value=invalid):
                with self.assertRaisesRegex(dm.MonitorError, "DISK_INVALID"):
                    dm.LocalCapacityAdapter().measure(folder, dm.Budget(10))

    def test_missing_identity_blocks_normal(self):
        report = run(identity=None)
        self.assertEqual("unknown", report["status"])
        self.assertEqual(2, report["exit_code"])
        self.assertIn("IDENTITY_INVALID", report["targets"]["db"]["reasons"])

    def test_bad_identity_preserves_observed_critical(self):
        report = run(TransitionTests.CRITICAL, identity=("one",))
        self.assertEqual("critical", report["status"])
        self.assertIn("IDENTITY_INVALID", report["targets"]["db"]["reasons"])
        self.assertIsNotNone(report["targets"]["db"]["capacity"])

    def test_missing_identity_preserves_warning_through_unknown(self):
        first = run(TransitionTests.WARNING, identity=None)
        failed = run(old=first["next_state"], identity=None, now=1001)
        record = next(iter(failed["next_state"]["records"].values()))
        self.assertEqual("warning", record["last_risk"])
        self.assertNotIn("recovered", [e["kind"] for e in failed["events"]])

    def test_empty_adapter_capacity_not_replaced_with_normal(self):
        self.assertEqual("unknown", run(raw={})["status"])

    def test_event_delivery_fields_are_proposals_only(self):
        first = run(TransitionTests.WARNING)
        event = json.loads(dm.render(first))["events"][0]
        self.assertFalse(event["delivery_verified"])
        self.assertEqual("not_sent_no_sender", event["plan"])
        self.assertNotIn("sent_at", event)
        self.assertNotIn("last_successful_delivery_at", first["next_state"])



class RiskAttributionRegressionTests(unittest.TestCase):
    C = {"total_bytes": 1000, "used_bytes": 950, "free_bytes": 50}
    W = {"total_bytes": 1000, "used_bytes": 850, "free_bytes": 150}
    A = ("device-a", "fs-a")
    B = ("device-b", "fs-b")

    def row(self, report):
        return next(iter(report["next_state"]["records"].values()))

    def kinds(self, report):
        return [event["kind"] for event in report["events"]]

    def sequence(self, steps):
        state, reports = None, []
        for index, (raw, identity, error) in enumerate(steps):
            report = run(raw, old=state, identity=identity, error=error, now=1000+index)
            state = dm.json_value(json.dumps(report["next_state"]).encode())
            reports.append(report)
        return reports

    def test_identified_normal_unknown_critical_identified_normal(self):
        a, risk, end = self.sequence([(NORMAL,self.A,None),(self.C,None,None),(NORMAL,self.A,None)])
        self.assertNotIn("recovered", self.kinds(end))
        self.assertEqual("critical", self.row(end)["unidentified_risk"])
        self.assertEqual("unknown", end["status"])
        self.assertEqual("normal", end["targets"]["db"]["status"])
        self.assertEqual(self.row(a)["filesystem_id"], self.row(risk)["filesystem_id"])
        self.assertIsNone(self.row(risk)["risk_filesystem_id"])
        self.assertEqual({}, self.row(risk)["known_risks"])

    def test_identified_normal_unknown_warning_identified_normal(self):
        _, risk, end = self.sequence([(NORMAL,self.A,None),(self.W,None,None),(NORMAL,self.A,None)])
        self.assertEqual("warning", risk["status"])
        self.assertEqual("warning", self.row(end)["unidentified_risk"])
        self.assertNotIn("recovered", self.kinds(end))
        self.assertEqual("unknown", end["status"])

    def test_same_filesystem_confirmed_recovery(self):
        risk, end = self.sequence([(self.C,self.A,None),(NORMAL,self.A,None)])
        self.assertEqual(["recovered"], self.kinds(end))
        self.assertEqual("normal", end["status"])
        self.assertIsNone(self.row(end)["last_risk"])
        self.assertEqual(self.row(risk)["filesystem_id"], end["events"][0]["recovery_filesystem_id"])

    def test_unknown_inspection_does_not_lose_identified_risk(self):
        risk, failed, end = self.sequence([(self.C,self.A,None),(NORMAL,None,PermissionError()),(NORMAL,self.A,None)])
        fs = self.row(risk)["filesystem_id"]
        self.assertEqual({fs:"critical"}, self.row(failed)["known_risks"])
        self.assertIsNone(self.row(failed)["unidentified_risk"])
        self.assertEqual(["recovered"], self.kinds(end))
        self.assertEqual("normal", end["status"])

    def test_different_normal_filesystem_cannot_clear_known_risk(self):
        risk, end = self.sequence([(self.C,self.A,None),(NORMAL,self.B,None)])
        fs = self.row(risk)["filesystem_id"]
        self.assertNotIn("recovered", self.kinds(end))
        self.assertEqual({fs:"critical"}, self.row(end)["known_risks"])
        self.assertEqual(fs, self.row(end)["risk_filesystem_id"])
        self.assertNotEqual(fs, self.row(end)["filesystem_id"])
        self.assertEqual("unknown", end["status"])

    def test_unknown_critical_then_other_normal_remains_unresolved(self):
        _, end = self.sequence([(self.C,None,None),(NORMAL,self.B,None)])
        self.assertNotIn("recovered", self.kinds(end))
        self.assertEqual("critical", self.row(end)["last_risk"])
        self.assertIsNone(self.row(end)["risk_filesystem_id"])
        self.assertEqual("unknown", end["status"])

    def test_unidentified_critical_suppression_and_reminder(self):
        first=run(self.C, identity=None, now=1000)
        held=run(self.C, identity=None, old=first["next_state"], now=1059)
        reminder=run(self.C, identity=None, old=held["next_state"], now=1060)
        self.assertEqual([], held["events"])
        self.assertEqual(["reminder"], self.kinds(reminder))
        self.assertEqual(2, self.row(reminder)["counter"])
        self.assertNotEqual(first["events"][0]["event_id"], reminder["events"][0]["event_id"])
        self.assertEqual("critical", self.row(reminder)["unidentified_risk"])

    def test_identified_and_unidentified_risks_remain_separate(self):
        risk, anon, end = self.sequence([(self.C,self.A,None),(self.C,None,None),(NORMAL,self.A,None)])
        self.assertEqual(["recovered"], self.kinds(end))
        self.assertEqual("critical", end["events"][0]["unresolved_unidentified_risk"])
        self.assertEqual({}, self.row(end)["known_risks"])
        self.assertEqual("critical", self.row(end)["unidentified_risk"])
        self.assertEqual("unknown", end["status"])

    def test_unknown_then_known_risk_then_scoped_recovery(self):
        _, known, end = self.sequence([(self.C,None,None),(self.C,self.A,None),(NORMAL,self.A,None)])
        fs = self.row(known)["filesystem_id"]
        self.assertEqual({fs:"critical"}, self.row(known)["known_risks"])
        self.assertEqual(["recovered"], self.kinds(end))
        self.assertEqual(fs, end["events"][0]["recovery_filesystem_id"])
        self.assertEqual("critical", self.row(end)["unidentified_risk"])
        self.assertEqual("unknown", end["status"])

    def test_unidentified_critical_not_downgraded_by_unidentified_warning(self):
        _, end = self.sequence([(self.C,None,None),(self.W,None,None)])
        self.assertEqual("warning", end["status"])
        self.assertEqual("critical", self.row(end)["unidentified_risk"])
        self.assertNotIn("eased", self.kinds(end))

    def test_roundtrip_does_not_migrate_anonymous_risk_to_id(self):
        normal=run(identity=self.A)
        risk=run(self.C,identity=None,old=normal["next_state"],now=1001)
        state=json.loads(json.dumps(risk["next_state"]))
        end=run(identity=self.A,old=state,now=1002)
        self.assertNotIn("recovered", self.kinds(end))
        self.assertEqual("critical", self.row(end)["unidentified_risk"])

    def test_v1_ambiguous_state_is_not_trusted_or_reset(self):
        state=run(self.C,identity=self.A)["next_state"]
        state["schema_version"]=1
        for row in state["records"].values():
            for field in ("known_risks","unidentified_risk","risk_filesystem_id"):
                row.pop(field)
        report=run(old=state,now=1001)
        self.assertEqual("STATE_UNTRUSTED",report["reason"])
        self.assertEqual("unknown",report["status"])
        self.assertEqual([],report["events"])
        self.assertIsNone(report["next_state"])

    def test_v1_does_not_hide_current_critical(self):
        state=run()["next_state"]
        state["schema_version"]=1
        report=run(self.C,old=state,now=1001)
        self.assertEqual("critical",report["status"])
        self.assertIsNone(report["next_state"])

    def test_malformed_fs_identifiers_fail_closed(self):
        for field in ("filesystem_id","risk_filesystem_id"):
            for value in (None,True,123,[],"bad-id"):
                state=copy.deepcopy(run(self.C,identity=self.A)["next_state"])
                next(iter(state["records"].values()))[field]=value
                with self.subTest(field=field,value=value):
                    report=run(old=state,now=1001)
                    self.assertIsNone(report["next_state"])
                    self.assertNotIn("recovered",self.kinds(report))

    def test_missing_risk_fields_fail_closed(self):
        for field in ("filesystem_id","risk_filesystem_id","known_risks","unidentified_risk"):
            state=copy.deepcopy(run(self.C)["next_state"])
            next(iter(state["records"].values())).pop(field)
            self.assertIsNone(run(old=state,now=1001)["next_state"])

    def test_forged_summary_is_rejected(self):
        state=run(self.C,identity=None)["next_state"]
        self.row({"next_state":state})["last_risk"]=None
        self.assertIsNone(run(old=state,now=1001)["next_state"])

    def test_pending_risk_survives_multiple_normal_observations(self):
        risk=run(self.C,identity=None)
        state=risk["next_state"]
        for now in (1001,1002,1060,2000):
            report=run(old=state,identity=self.A,now=now)
            self.assertNotIn("recovered",self.kinds(report))
            self.assertEqual("critical",self.row(report)["unidentified_risk"])
            self.assertEqual("unknown",report["status"])
            state=json.loads(json.dumps(report["next_state"]))

    def test_config_change_with_pending_risk_needs_review(self):
        risk=run(self.C,identity=None)
        report=run(cfg=config(reminder_seconds=120),old=risk["next_state"],now=1001)
        self.assertEqual("config_changed_with_unresolved_risk",report["state_status"])
        self.assertEqual("unknown",report["status"])
        self.assertIsNone(report["next_state"])
        self.assertEqual([],report["events"])

    def test_clean_config_change_retains_existing_reset_contract(self):
        first=run()
        report=run(cfg=config(reminder_seconds=120),old=first["next_state"],now=1001)
        self.assertEqual("config_reset",report["state_status"])
        self.assertEqual("normal",report["status"])

    def test_old_state_is_not_modified(self):
        state=run(self.C,identity=None)["next_state"]
        expected=copy.deepcopy(state)
        run(old=state,now=1001)
        self.assertEqual(expected,state)

    def test_known_volume_risks_do_not_disappear_on_switch(self):
        a,b,end=self.sequence([(self.C,self.A,None),(self.W,self.B,None),(NORMAL,self.B,None)])
        self.assertEqual(2,len(self.row(b)["known_risks"]))
        self.assertEqual({self.row(a)["filesystem_id"]:"critical"},self.row(end)["known_risks"])
        self.assertEqual("unknown",end["status"])

    def test_risk_ledger_bound_fails_closed_without_partial_events(self):
        state=run(self.C,identity=self.A)["next_state"]
        row=next(iter(state["records"].values()))
        row["known_risks"]={dm.digest(["volume",i]):"critical" for i in range(dm.MAX_RISK_FILESYSTEMS)}
        row["risk_filesystem_id"]=None
        report=run(self.C,identity=self.B,old=state,now=1001)
        self.assertIsNone(report["next_state"])
        self.assertEqual([],report["events"])
        self.assertEqual("critical",report["status"])

    def test_no_delivery_claim_even_for_recovered_known_risk(self):
        _,end=self.sequence([(self.C,self.A,None),(NORMAL,self.A,None)])
        self.assertIs(end["notification_sent"],False)
        self.assertIs(end["events"][0]["delivery_verified"],False)
        self.assertEqual("not_sent_no_sender",end["events"][0]["plan"])

    def test_replay_and_counter_contract(self):
        first=run(self.C,identity=None)
        state=json.loads(json.dumps(first["next_state"]))
        a=run(self.C,identity=None,old=state,now=1060)
        b=run(self.C,identity=None,old=state,now=1060)
        self.assertEqual(a["events"],b["events"])
        self.assertEqual(2,self.row(a)["counter"])
        self.assertEqual(1,self.row(first)["counter"])


if __name__ == "__main__":
    unittest.main()

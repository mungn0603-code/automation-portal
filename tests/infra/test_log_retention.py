"""Synthetic metadata and disposable fixtures only; no Docker/DB/HTTP."""
import ast
import contextlib
import copy
import datetime as dt
import importlib.util
import io
import json
import os
from pathlib import Path
import stat
import sys
import tempfile
import types
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("log_retention", ROOT / "ops/log_retention.py")
logs = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = logs
spec.loader.exec_module(logs)
NOW = dt.datetime(2026, 11, 24, tzinfo=dt.timezone.utc).timestamp()


def config(**updates):
    value = {"schema_version": 1, "project": "demo",
             "disk": {"max_used_percent": 80, "min_free_bytes": 100},
             "services": {name: {"storage": "archive", "date_rotation": "daily",
                                "retention_days": 14, "max_file_bytes": 1000, "max_files": 100}
                          for name in logs.CORE}}
    value.update(updates)
    return logs.config_from(value)


def entry(age=1, size=10, name="private.log"):
    return {"identity": (name, 1, 2), "size": size, "mtime": NOW - age * logs.DAY,
            "allocated_hint": 8}


class FakeAdapter:
    pinned = True
    def __init__(self):
        self.rows = {s: [entry()] for s in logs.SERVICES}
        self.error = None
        self.disk_error = None
        self.space = {"total_bytes": 1000, "used_bytes": 400, "free_bytes": 600}
        self.calls = []

    def open(self, root, project, budget):
        self.calls.append("open")
        budget.check()
        if self.error:
            raise self.error

    def scan(self, name, budget):
        self.calls.append(name)
        value = self.rows[name]
        if isinstance(value, Exception):
            raise value
        for _ in value:
            budget.check(entry=True)
        return copy.deepcopy(value)

    def guard(self):
        pass

    def disk(self, budget):
        budget.check()
        if self.disk_error:
            raise self.disk_error
        return self.space

    def close(self):
        self.calls.append("close")


class PolicyTest(unittest.TestCase):
    def report(self, adapter=None, cfg=None, **kwargs):
        return logs.diagnose(cfg or config(), "synthetic", inspect=True,
                             adapter=adapter or FakeAdapter(), now=NOW, **kwargs)

    def test_normal_metadata_contract(self):
        report = self.report()
        self.assertEqual(("ok", 0), (report["status"], report["exit_code"]))
        self.assertEqual("metadata_and_declared_policy_only", report["scope"])
        self.assertFalse(report["retention_verified"])
        self.assertFalse(report["policy_applied"])

    def test_younger_than_14_days(self):
        adapter = FakeAdapter(); adapter.rows["api"] = [entry(age=13)]
        self.assertEqual(0, self.report(adapter)["services"]["api"]["expired_mtime_count"])

    def test_exact_14_days_retained(self):
        adapter = FakeAdapter(); adapter.rows["api"] = [entry(age=14)]
        report = self.report(adapter)
        self.assertEqual("ok", report["services"]["api"]["status"])
        self.assertEqual(0, report["services"]["api"]["plan"]["candidate_count"])

    def test_older_than_14_days_proposal_only(self):
        adapter = FakeAdapter(); adapter.rows["api"] = [entry(age=14 + 1/logs.DAY)]
        report = self.report(adapter)
        self.assertEqual(("policy_gap", 1), (report["status"], report["exit_code"]))
        row = report["services"]["api"]
        self.assertEqual(1, row["expired_mtime_count"])
        self.assertEqual(1, row["plan"]["candidate_count"])
        self.assertFalse(row["plan"]["executable"])
        self.assertFalse(report["deletion_executed"])

    def test_no_date_rotation(self):
        cfg = config(); cfg["services"]["api"]["date_rotation"] = "none"
        self.assertIn("DATE_ROTATION_UNCONFIRMED", self.report(cfg=cfg)["services"]["api"]["reasons"])

    def test_size_rotation_not_time_retention(self):
        cfg = config(); cfg["services"]["api"]["date_rotation"] = "unknown"
        self.assertEqual("policy_gap", self.report(cfg=cfg)["status"])

    def test_wrong_retention_days(self):
        cfg = config(); cfg["services"]["api"]["retention_days"] = 7
        self.assertIn("RETENTION_POLICY_NOT_14_DAYS", self.report(cfg=cfg)["services"]["api"]["reasons"])

    def test_size_caps_unconfigured(self):
        cfg = config(); cfg["services"]["api"]["max_files"] = None
        self.assertIn("SIZE_ROTATION_UNCONFIGURED", self.report(cfg=cfg)["services"]["api"]["reasons"])

    def test_large_file_metadata_only(self):
        adapter = FakeAdapter(); adapter.rows["api"] = [entry(size=2**40)]
        report = self.report(adapter)
        self.assertEqual(2**40, report["services"]["api"]["logical_bytes"])
        self.assertIn("FILE_SIZE_LIMIT_EXCEEDED", report["services"]["api"]["reasons"])

    def test_file_count_limit(self):
        cfg = config(); cfg["services"]["api"]["max_files"] = 1
        adapter = FakeAdapter(); adapter.rows["api"] = [entry(), entry()]
        self.assertIn("FILE_COUNT_LIMIT_EXCEEDED", self.report(adapter, cfg)["services"]["api"]["reasons"])

    def test_oldest_mtime_not_event_time(self):
        row = self.report()["services"]["api"]
        self.assertIsNotNone(row["oldest_mtime_utc"])
        self.assertEqual("unknown", row["oldest_log_timestamp"])
        self.assertFalse(row["collection_verified"])

    def test_empty_archive_not_collection_proof(self):
        adapter = FakeAdapter(); adapter.rows["api"] = []
        row = self.report(adapter)["services"]["api"]
        self.assertEqual("unknown", row["status"])
        self.assertEqual(0, row["file_count"])

    def test_future_mtime_unknown(self):
        adapter = FakeAdapter(); adapter.rows["api"] = [entry(age=-1)]
        row = self.report(adapter)["services"]["api"]
        self.assertEqual("unknown", row["status"])
        self.assertIn("FUTURE_MTIME", row["reasons"])

    def test_location_unknown(self):
        cfg = config(); cfg["services"]["api"]["storage"] = "unknown"
        self.assertIn("LOG_LOCATION_UNKNOWN", self.report(cfg=cfg)["services"]["api"]["reasons"])

    def test_docker_management_files_not_inspected(self):
        cfg = config(); cfg["services"]["api"]["storage"] = "docker"
        adapter = FakeAdapter()
        report = self.report(adapter, cfg)
        self.assertNotIn("api", adapter.calls)
        self.assertIn("DOCKER_DRIVER_NOT_OBSERVED", report["services"]["api"]["reasons"])

    def test_unconfigured_driver_not_assumed(self):
        self.assertEqual("unknown", self.report()["services"]["db"]["declared_driver"])
        self.assertFalse(self.report()["services"]["db"]["driver_verified"])

    def test_disabled_optional_no_scan(self):
        adapter = FakeAdapter()
        report = self.report(adapter)
        self.assertNotIn("nlp", adapter.calls)
        self.assertEqual("disabled", report["services"]["nlp"]["status"])

    def test_incident_hold_blocks_candidates(self):
        cfg = config(); cfg["services"]["api"]["incident_hold"] = True
        adapter = FakeAdapter(); adapter.rows["api"] = [entry(age=20)]
        row = self.report(adapter, cfg)["services"]["api"]
        self.assertEqual(1, row["expired_mtime_count"])
        self.assertEqual(0, row["plan"]["candidate_count"])
        self.assertIn("INCIDENT_HOLD", row["plan"]["blockers"])

    def test_opaque_ids_are_not_paths_and_change_per_run(self):
        adapter = FakeAdapter(); adapter.rows["api"] = [entry(age=20, name="secret-token.log")]
        one, two = self.report(adapter), self.report(adapter)
        self.assertNotEqual(one["services"]["api"]["plan"]["candidate_ids"],
                            two["services"]["api"]["plan"]["candidate_ids"])
        self.assertNotIn("secret-token", logs.render(one))

    def test_plan_ids_bounded(self):
        adapter = FakeAdapter(); adapter.rows["api"] = [entry(age=20, name=str(n)) for n in range(30)]
        plan = self.report(adapter)["services"]["api"]["plan"]
        self.assertEqual(30, plan["candidate_count"])
        self.assertEqual(20, len(plan["candidate_ids"]))
        self.assertTrue(plan["ids_truncated"])

    def test_default_no_filesystem_adapter_calls(self):
        adapter = FakeAdapter()
        report = logs.diagnose(config(), adapter=adapter)
        self.assertEqual([], adapter.calls)
        self.assertEqual(("not_checked", 2), (report["status"], report["exit_code"]))

    def test_missing_path_sanitized(self):
        adapter = FakeAdapter(); adapter.error = FileNotFoundError("/private/token")
        report = self.report(adapter)
        self.assertEqual("PATH_MISSING", report["reason"])
        self.assertNotIn("/private", logs.render(report))

    def test_access_denied_sanitized(self):
        adapter = FakeAdapter(); adapter.rows["api"] = PermissionError("private-password")
        report = self.report(adapter)
        self.assertIn("ACCESS_DENIED", report["services"]["api"]["reasons"])
        self.assertNotIn("private-password", logs.render(report))

    def test_entry_limit(self):
        adapter = FakeAdapter(); adapter.rows["api"] = [entry() for _ in range(10)]
        cfg = config(max_entries=3)
        self.assertIn("ENTRY_LIMIT", logs.render(self.report(adapter, cfg)))

    def test_deadline(self):
        ticks = iter([0, 0, 100] + [100]*30)
        adapter = FakeAdapter()
        report = self.report(adapter, clock=lambda: next(ticks))
        self.assertEqual("DEADLINE", report["reason"])
        self.assertNotIn("api", adapter.calls)

    def test_cleanup_called_on_failure(self):
        adapter = FakeAdapter(); adapter.error = PermissionError()
        self.report(adapter)
        self.assertEqual("close", adapter.calls[-1])

    def test_file_change_unknown_without_plan(self):
        adapter = FakeAdapter(); adapter.rows["api"] = logs.CheckError("FILE_CHANGED")
        row = self.report(adapter)["services"]["api"]
        self.assertEqual("unknown", row["status"])
        self.assertEqual(0, row["plan"]["candidate_count"])

    def test_unpinned_adapter_unknown(self):
        adapter = FakeAdapter(); adapter.pinned = False
        self.assertEqual("unknown", self.report(adapter)["status"])

    def test_json_schema_and_text(self):
        report = self.report()
        self.assertEqual(set(logs.report_template()), set(report))
        self.assertEqual(report, json.loads(logs.render(report)))
        self.assertIn("Proposal only", logs.render(report, "text"))

    def test_output_limit(self):
        report = self.report(); report["reason"] = "x" * logs.MAX_OUTPUT
        with self.assertRaises(logs.CheckError):
            logs.render(report)


class DiskTest(unittest.TestCase):
    def check(self, raw, **threshold):
        return logs.disk_result(raw, {"max_used_percent": None, "min_free_bytes": None, **threshold})

    def test_usage_equal_threshold_risk(self):
        result = self.check({"total_bytes": 100, "used_bytes": 80, "free_bytes": 20}, max_used_percent=80)
        self.assertEqual("disk_risk", result["status"])

    def test_usage_below_threshold_ok(self):
        self.assertEqual("ok", self.check({"total_bytes": 100, "used_bytes": 79, "free_bytes": 21},
                                         max_used_percent=80)["status"])

    def test_free_equal_threshold_ok(self):
        self.assertEqual("ok", self.check({"total_bytes": 100, "used_bytes": 80, "free_bytes": 20},
                                         min_free_bytes=20)["status"])

    def test_free_below_threshold_risk(self):
        self.assertEqual("disk_risk", self.check({"total_bytes": 100, "used_bytes": 81, "free_bytes": 19},
                                                min_free_bytes=20)["status"])

    def test_thresholds_unconfigured_unknown(self):
        self.assertEqual("unknown", self.check({"total_bytes": 100, "used_bytes": 1, "free_bytes": 99})["status"])

    def test_invalid_disk_measurement(self):
        for raw in ({"total_bytes": 0, "used_bytes": 0, "free_bytes": 0},
                    {"total_bytes": 100, "used_bytes": 90, "free_bytes": 90},
                    {"total_bytes": 100, "used_bytes": -1, "free_bytes": 99}):
            with self.subTest(raw=raw), self.assertRaises(logs.CheckError):
                self.check(raw)

    def test_disk_failure_unknown(self):
        adapter = FakeAdapter(); adapter.disk_error = OSError("sensitive")
        report = PolicyTest().report(adapter)
        self.assertEqual("unknown", report["disk"]["status"])
        self.assertNotIn("sensitive", logs.render(report))

    def test_disk_risk_exit_3(self):
        adapter = FakeAdapter(); adapter.space = {"total_bytes": 1000, "used_bytes": 900, "free_bytes": 100}
        report = PolicyTest().report(adapter)
        self.assertEqual(("disk_risk", 3), (report["status"], report["exit_code"]))
        self.assertIsNone(report["disk"]["growth_bytes_per_day"])


class InputSafetyTest(unittest.TestCase):
    def test_bad_config(self):
        for value in ([], {}, {"schema_version": True, "project": "demo"},
                      {"schema_version": 1, "project": "../private"},
                      {"schema_version": 1, "project": "demo", "unknown": 1}):
            with self.subTest(value=value), self.assertRaises(logs.CheckError):
                logs.config_from(value)

    def test_core_cannot_disable(self):
        with self.assertRaises(logs.CheckError):
            config(services={"api": {"enabled": False}})

    def test_bounded_limits(self):
        for kwargs in ({"max_entries": 10001}, {"deadline_seconds": 61},
                       {"disk": {"max_used_percent": float("nan")}}):
            with self.subTest(kwargs=kwargs), self.assertRaises(logs.CheckError):
                config(**kwargs)

    def test_unc_and_traversal_refused(self):
        for path in ("//server/share", "\\\\server\\share", "../private"):
            with self.subTest(path=path), self.assertRaises(logs.CheckError):
                logs.no_remote_path(path)

    def test_native_fallback_refuses_before_access(self):
        adapter = logs.MetadataAdapter(); adapter.pinned = False
        with patch.object(logs, "no_links") as access, self.assertRaisesRegex(logs.CheckError, "PATH_RACE_GUARD_UNAVAILABLE"):
            adapter.open("synthetic", "demo", logs.Budget(10, 20))
        access.assert_not_called()

    def test_duplicate_json_config_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "config.json"
            path.write_text('{"schema_version":1,"project":"a","project":"b"}', encoding="utf-8")
            with self.assertRaises(logs.CheckError):
                logs.read_config(path)

    def test_oversized_config_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "config.json"; path.write_bytes(b" " * 32769)
            with self.assertRaises(logs.CheckError):
                logs.read_config(path)

    def test_bad_json_and_utf8(self):
        for raw in (b"\xff", b"{", b"[" * 1100 + b"]" * 1100):
            with self.subTest(raw=raw[:5]), self.assertRaises((logs.CheckError, ValueError, UnicodeError, RecursionError)):
                logs.json_value(raw)

    def test_invalid_cli_no_secret_echo(self):
        with contextlib.redirect_stdout(io.StringIO()) as output, contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(2, logs.main(["--token=synthetic-secret"]))
        self.assertNotIn("synthetic-secret", output.getvalue())
        self.assertEqual(set(logs.report_template()), set(json.loads(output.getvalue())))

    def test_cli_default_does_not_open_archive(self):
        with patch.object(logs, "read_config", return_value=config()), patch.object(logs.MetadataAdapter, "open") as opened, contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(2, logs.main(["--config", "synthetic.json"]))
        opened.assert_not_called()

    def test_no_write_delete_or_network_api(self):
        tree = ast.parse((ROOT / "ops/log_retention.py").read_text(encoding="utf-8"))
        imports = {n.names[0].name.split(".")[0] for n in ast.walk(tree) if isinstance(n, ast.Import)}
        self.assertFalse(imports & {"subprocess", "urllib", "requests", "socket"})
        attributes = {n.func.attr for n in ast.walk(tree) if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute)}
        self.assertFalse(attributes & {"unlink", "rmtree", "remove", "truncate", "rename", "write", "write_text", "write_bytes"})

    def test_special_metadata_rejected(self):
        parent = types.SimpleNamespace(st_dev=1)
        for mode, links, attr in ((stat.S_IFLNK,1,0),(stat.S_IFDIR,1,0),
                                  (stat.S_IFIFO,1,0),(stat.S_IFREG,2,0),(stat.S_IFREG,1,0x400)):
            meta = types.SimpleNamespace(st_mode=mode, st_nlink=links, st_dev=1, st_file_attributes=attr)
            with self.subTest(mode=mode,links=links,attr=attr), self.assertRaises(logs.CheckError):
                logs.MetadataAdapter.valid_file(meta,parent)

    def test_cross_device_refused(self):
        with self.assertRaisesRegex(logs.CheckError, "DEVICE_CHANGED"):
            logs.MetadataAdapter.valid_file(types.SimpleNamespace(st_mode=stat.S_IFREG, st_nlink=1, st_dev=2),
                                            types.SimpleNamespace(st_dev=1))


class RealTemporaryMetadataTest(unittest.TestCase):
    def fixture(self, root):
        (root / logs.MARKER).write_text(json.dumps({"schema_version":1,"purpose":logs.PURPOSE,"project":"demo"}),encoding="utf-8")
        for name in logs.CORE:
            (root / name).mkdir()
            path = root / name / "service.log"
            path.write_bytes(b"synthetic private payload; never read by inspector")
            os.utime(path, (NOW-100, NOW-100))

    def report(self, root, adapter=None, cfg=None):
        return logs.diagnose(cfg or config(), root, inspect=True, adapter=adapter, now=NOW)

    def test_real_temp_metadata_and_log_unchanged(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            before = (root/"api/service.log").read_bytes()
            report = self.report(root)
            expected = "ok" if logs.MetadataAdapter().pinned else "unknown"
            self.assertEqual(expected, report["status"])
            self.assertFalse(report["deletion_executed"])
            self.assertEqual(before, (root/"api/service.log").read_bytes())
            self.assertNotIn("service.log", logs.render(report))
            self.assertNotIn(tmp, logs.render(report))

    def test_missing_root(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = self.report(Path(tmp)/"missing")
            self.assertEqual("unknown", report["status"])

    def test_bad_owner(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            (root/logs.MARKER).write_text("{}", encoding="utf-8")
            self.assertEqual("unknown", self.report(root)["status"])

    def test_bad_filename(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp); self.fixture(root)
            (root/"api"/"secret-token.env").write_text("synthetic",encoding="utf-8")
            report=self.report(root)
            self.assertNotEqual("ok",report["status"])
            self.assertNotIn("secret-token",logs.render(report))

    def test_nested_dir_not_traversed(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp); self.fixture(root)
            (root/"api"/"nested.log").mkdir()
            self.assertNotEqual("ok", self.report(root)["status"])

    def test_active_append_detected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp); self.fixture(root)
            class Changing(logs.MetadataAdapter):
                @staticmethod
                def valid_file(info,parent):
                    logs.MetadataAdapter.valid_file(info,parent)
                    (root/"api/service.log").write_bytes(b"changed synthetic payload")
            self.assertNotEqual("ok", self.report(root,Changing())["status"])

    def test_large_sparse_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp); self.fixture(root)
            with (root/"api/huge.log").open("wb") as stream:
                stream.truncate(512*2**20)
            os.utime(root/"api/huge.log",(NOW-100,NOW-100))
            report=self.report(root)
            self.assertEqual("policy_gap" if logs.MetadataAdapter().pinned else "unknown",report["status"])

    def test_many_files_limited(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp); self.fixture(root)
            for i in range(30):
                (root/"api"/(str(i)+".log")).write_bytes(b"x")
            report=self.report(root,cfg=config(max_entries=5))
            self.assertNotEqual("ok",report["status"])

    def test_symlink_does_not_escape(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp); self.fixture(root)
            adapter=logs.MetadataAdapter()
            if adapter.pinned:
                os.symlink(root/"web/service.log",root/"api/link.log")
            else:
                adapter.pinned=False
            self.assertNotEqual("ok",self.report(root,adapter)["status"])

    def test_hardlink_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp); self.fixture(root)
            adapter=logs.MetadataAdapter()
            if adapter.pinned:
                os.link(root/"web/service.log",root/"api/hard.log")
            self.assertNotEqual("ok",self.report(root,adapter)["status"] if adapter.pinned else "unknown")


class FinalBoundaryTest(unittest.TestCase):
    def test_root_change_discards_stale_candidates(self):
        adapter = FakeAdapter()
        adapter.rows["api"] = [entry(age=20)]
        adapter.guard = lambda: (_ for _ in ()).throw(logs.CheckError("PATH_CHANGED"))
        report = PolicyTest().report(adapter)
        self.assertEqual("unknown", report["status"])
        self.assertEqual(0, report["services"]["api"]["plan"]["candidate_count"])

    def test_metadata_inspector_never_opens_log_contents(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp); RealTemporaryMetadataTest().fixture(root)
            adapter=logs.MetadataAdapter()
            original=logs.os.open
            opened=[]
            def observe(path,*args,**kwargs):
                opened.append(str(path))
                return original(path,*args,**kwargs)
            with patch.object(logs.os,"open",side_effect=observe):
                RealTemporaryMetadataTest().report(root,adapter)
            self.assertFalse(any(name.endswith(".log") for name in opened))

    def test_marker_change_detected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp); RealTemporaryMetadataTest().fixture(root)
            adapter=logs.MetadataAdapter()
            if adapter.pinned:
                adapter.open(root,"demo",logs.Budget(10,100))
                try:
                    (root/logs.MARKER).write_text("{}",encoding="utf-8")
                    with self.assertRaisesRegex(logs.CheckError,"PATH_CHANGED"):
                        adapter.guard()
                finally:
                    adapter.close()
            else:
                with self.assertRaisesRegex(logs.CheckError,"PATH_RACE_GUARD_UNAVAILABLE"):
                    adapter.open(root,"demo",logs.Budget(10,100))

    def test_quoted_json_brackets_are_not_nesting(self):
        raw=json.dumps({"value":"["*1000}).encode()
        self.assertEqual("["*1000,logs.json_value(raw)["value"])



class ReviewBoundaryTest(unittest.TestCase):
    def test_missing_stat_dir_fd_refused_before_access(self):
        with patch.object(logs.os, "supports_dir_fd", {logs.os.open}):
            adapter = logs.MetadataAdapter()
        self.assertFalse(adapter.pinned)
        with patch.object(logs, "no_links") as access:
            with self.assertRaisesRegex(logs.CheckError, "PATH_RACE_GUARD_UNAVAILABLE"):
                adapter.open("synthetic", "demo", logs.Budget(10, 20))
        access.assert_not_called()

    def test_missing_nofollow_capability_refused(self):
        with patch.object(logs.os, "supports_follow_symlinks", set()):
            self.assertFalse(logs.MetadataAdapter().pinned)

    def test_risk_observation_survives_final_path_failure(self):
        adapter = FakeAdapter()
        adapter.space = {"total_bytes": 1000, "used_bytes": 900, "free_bytes": 100}
        adapter.rows["api"] = [entry(age=20)]
        adapter.guard = lambda: (_ for _ in ()).throw(logs.CheckError("PATH_CHANGED"))
        report = PolicyTest().report(adapter)
        self.assertEqual("unknown", report["status"])
        self.assertEqual("unknown", report["disk"]["status"])
        self.assertEqual("disk_risk", report["disk"]["unverified_observation"]["status"])
        self.assertIn("disk unverified observation: disk_risk", logs.render(report, "text"))
        self.assertEqual(0, report["services"]["api"]["plan"]["candidate_count"])

    def test_deadline_after_measurement_invalidates_proposals(self):
        ticks = [0]
        adapter = FakeAdapter()
        adapter.rows["api"] = [entry(age=20)]
        original = adapter.disk
        def disk(budget):
            result = original(budget)
            ticks[0] = 100
            return result
        adapter.disk = disk
        report = PolicyTest().report(adapter, clock=lambda: ticks[0])
        self.assertEqual("unknown", report["status"])
        self.assertEqual(["DEADLINE"], report["disk"]["reasons"])
        self.assertEqual(0, report["services"]["api"]["plan"]["candidate_count"])

    def test_risk_with_unknown_service_keeps_exit_3(self):
        adapter = FakeAdapter()
        adapter.space = {"total_bytes": 1000, "used_bytes": 900, "free_bytes": 100}
        adapter.rows["api"] = PermissionError()
        report = PolicyTest().report(adapter)
        self.assertEqual(("disk_risk", 3), (report["status"], report["exit_code"]))
        self.assertEqual("unknown", report["services"]["api"]["status"])

    def test_kst_and_utc_cutoff_are_same_instant(self):
        kst = dt.timezone(dt.timedelta(hours=9))
        instant = dt.datetime.fromtimestamp(NOW, dt.timezone.utc).astimezone(kst).timestamp()
        adapter = FakeAdapter()
        adapter.rows["api"] = [entry(age=14), entry(age=14 + 0.001)]
        report = logs.diagnose(
            config(), "synthetic", True, adapter, now=instant)
        self.assertEqual(1, report["services"]["api"]["expired_mtime_count"])

    def test_nonfinite_timestamp_unknown(self):
        for value in (float("nan"), float("inf"), -1):
            adapter = FakeAdapter()
            adapter.rows["api"][0]["mtime"] = value
            with self.subTest(value=value):
                self.assertEqual("unknown", PolicyTest().report(adapter)["services"]["api"]["status"])

    def test_disk_reserved_blocks_are_not_used_bytes(self):
        result = logs.disk_result(
            {"total_bytes": 1000, "used_bytes": 400, "free_bytes": 500},
            {"max_used_percent": 80, "min_free_bytes": 100})
        self.assertEqual(40, result["used_percent"])
        self.assertEqual("ok", result["status"])



class MissingArchiveBoundaryTest(unittest.TestCase):
    def assert_invalidated(self, report, code):
        self.assertEqual(("unknown", 2), (report["status"], report["exit_code"]))
        self.assertEqual(code, report["reason"])
        self.assertEqual(["PATH_MISSING"] if code == "PATH_MISSING" else [code],
                         report["disk"]["reasons"])
        for row in report["services"].values():
            if row["enabled"] and row["storage"] == "archive":
                plan = row["plan"]
                self.assertEqual("unknown", row["status"])
                self.assertEqual((0, 0, [], False),
                                 (plan["candidate_count"], plan["candidate_logical_bytes"],
                                  plan["candidate_ids"], plan["ids_truncated"]))
                self.assertFalse(plan["executable"])
                self.assertIn("REVALIDATION_REQUIRED", plan["blockers"])
        self.assertFalse(report["deletion_executed"])
        self.assertFalse(report["policy_applied"])

    def final_failure(self, error, risk=False, count=3):
        adapter = FakeAdapter()
        adapter.rows["api"] = [entry(age=20, size=7, name=str(i)+".log")
                               for i in range(count)] + [entry(age=14, size=11)]
        if risk:
            adapter.space = {"total_bytes": 1000, "used_bytes": 900, "free_bytes": 100}
        adapter.guard = lambda: (_ for _ in ()).throw(error)
        return PolicyTest().report(adapter)

    def test_marker_missing_clears_all_plan_fields(self):
        self.assert_invalidated(self.final_failure(FileNotFoundError()), "PATH_MISSING")

    def test_truncated_candidate_ids_cleared(self):
        self.assert_invalidated(self.final_failure(FileNotFoundError(), count=25), "PATH_MISSING")

    def test_observed_log_metadata_preserved(self):
        report = self.final_failure(FileNotFoundError())
        row = report["services"]["api"]
        self.assertEqual((4, 32, 3), (row["file_count"], row["logical_bytes"],
                                    row["expired_mtime_count"]))
        self.assertIsNotNone(row["oldest_mtime_utc"])

    def test_prior_disk_risk_preserved(self):
        report = self.final_failure(FileNotFoundError(), risk=True)
        self.assert_invalidated(report, "PATH_MISSING")
        self.assertEqual("disk_risk", report["disk"]["unverified_observation"]["status"])
        self.assertEqual(900, report["disk"]["unverified_observation"]["used_bytes"])

    def test_prior_disk_normal_is_not_final_success(self):
        report = self.final_failure(FileNotFoundError())
        self.assert_invalidated(report, "PATH_MISSING")
        self.assertEqual("ok", report["disk"]["unverified_observation"]["status"])

    def test_existing_final_path_errors(self):
        for code in ("PATH_CHANGED", "LINK_REFUSED", "ROOT_UNSAFE", "OWNER_INVALID", "DEADLINE"):
            with self.subTest(code=code):
                self.assert_invalidated(self.final_failure(logs.CheckError(code)), code)

    def test_final_access_denied_invalidates(self):
        self.assert_invalidated(self.final_failure(PermissionError("private sentinel")),
                                "ACCESS_DENIED")

    def test_final_unexpected_failure_invalidates(self):
        self.assert_invalidated(self.final_failure(OSError("private sentinel")), "SCAN_FAILED")

    def test_disk_only_failure_preserves_separate_log_diagnostics(self):
        adapter = FakeAdapter()
        adapter.rows["api"] = [entry(age=20)]
        adapter.disk_error = OSError()
        report = PolicyTest().report(adapter)
        self.assertEqual(1, report["services"]["api"]["plan"]["candidate_count"])
        self.assertFalse(report["services"]["api"]["plan"]["executable"])
        self.assertEqual("unknown", report["disk"]["status"])

    def test_failure_output_has_no_private_details(self):
        report = self.final_failure(FileNotFoundError("private sentinel"))
        for format in ("json", "text"):
            self.assertNotIn("private sentinel", logs.render(report, format))

    def test_normal_proposals_and_boundary_unchanged(self):
        adapter = FakeAdapter()
        adapter.rows["api"] = [entry(age=20, size=7), entry(age=14, size=11)]
        row = PolicyTest().report(adapter)["services"]["api"]
        self.assertEqual((1, 7, 1), (row["plan"]["candidate_count"],
                                   row["plan"]["candidate_logical_bytes"],
                                   len(row["plan"]["candidate_ids"])))
        self.assertFalse(row["plan"]["executable"])

    def real_missing(self, kind, risk=False):
        if not logs.MetadataAdapter().pinned:
            self.skipTest("POSIX pinned-directory API required; native Windows remains blocked")
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / "archive"
            root.mkdir()
            RealTemporaryMetadataTest().fixture(root)
            for i in range(3):
                path = root / "api" / (str(i)+".log")
                path.write_bytes(b"synthetic")
                os.utime(path, (NOW-20*logs.DAY, NOW-20*logs.DAY))
            captured = []
            evaluate = logs.evaluate_files
            def observe(base, rows, policy, now, salt, service):
                evaluate(base, rows, policy, now, salt, service)
                if service == "api":
                    captured.append(copy.deepcopy(base))
            class Disappearing(logs.MetadataAdapter):
                def disk(self, budget):
                    result = super().disk(budget)
                    if kind == "marker":
                        (root / logs.MARKER).unlink()
                    else:
                        root.rename(Path(tmp) / "moved-archive")
                    return ({"total_bytes": 1000, "used_bytes": 900, "free_bytes": 100}
                            if risk else result)
            with patch.object(logs, "evaluate_files", side_effect=observe):
                report = RealTemporaryMetadataTest().report(root, Disappearing())
            self.assertEqual(3, captured[0]["plan"]["candidate_count"])
            self.assertEqual(27, captured[0]["plan"]["candidate_logical_bytes"])
            self.assert_invalidated(report, "PATH_MISSING")
            self.assertEqual(4, report["services"]["api"]["file_count"])
            if risk:
                self.assertEqual("disk_risk", report["disk"]["unverified_observation"]["status"])
            for format in ("json", "text"):
                rendered = logs.render(report, format)
                self.assertNotIn(str(root), rendered)
                self.assertNotIn("synthetic private payload", rendered)

    def test_real_marker_disappears_after_candidates(self):
        self.real_missing("marker")

    def test_real_root_disappears_after_candidates(self):
        self.real_missing("root")

    def test_real_marker_disappears_after_disk_risk(self):
        self.real_missing("marker", risk=True)


if __name__ == "__main__":
    unittest.main()

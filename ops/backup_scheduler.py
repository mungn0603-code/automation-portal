"""Disabled F19 scheduling entry point and synthetic orchestration only.

No operational transport, scheduler registration, webhook sender or delete executor.
Simulation uses a fresh private temporary journal; it never accepts source paths.
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import importlib.util
import json
import math
from pathlib import Path, PurePosixPath
import plistlib
import re
import tempfile
import threading

def module(name):
    spec = importlib.util.spec_from_file_location("scheduler_" + name, Path(__file__).with_name(name + ".py"))
    value = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(value)
    return value

s = module("backup_service_control")
r = module("backup_retention")
b = s.b
MAX_OUTPUT = 65536
MAX_RUNS = 1024
POST = ("publication", "compression", "encryption", "external_copy", "external_integrity", "retention")
STAGES = {"preflight", "stop", "drain", "writer_fencing", "notification", "capture", "restart", "health", *POST}
FAILURES = {"publication": "PUBLICATION_FAILED", "compression": "COMPRESSION_FAILED",
            "encryption": "ENCRYPTION_FAILED", "external_copy": "EXTERNAL_STORAGE_FAILED",
            "external_integrity": "EXTERNAL_INTEGRITY_FAILED", "retention": "RETENTION_FAILED"}
CODES = set(s.SAFE_ERRORS) | set(FAILURES.values()) | {
    "INPUT_INVALID", "SCHEDULE_INVALID", "TIMEZONE_UNVERIFIED", "TIMEZONE_MISMATCH",
    "POLICY_UNAPPROVED", "BACKUP_ALREADY_RUNNING", "RUN_ID_REUSED", "RUN_STATE_FULL",
    "RUN_OWNERSHIP_UNKNOWN", "STORAGE_ADAPTER_UNAVAILABLE", "RETENTION_POLICY_UNCONFIRMED",
    "SIMULATION_REUSED", "EVENT_GENERATION_FAILED", "RETENTION_TIME_MISMATCH", "UNKNOWN"}
HEX = re.compile(r"[0-9a-f]{64}\Z")
RUN = re.compile(r"[0-9]{8}T[0-9]{6}Z_[0-9a-f]{32}\Z")

class SchedulerError(ValueError):
    pass

def require(ok, code):
    if not ok:
        raise SchedulerError(code)

def safe_code(error):
    value = error.args[0] if isinstance(error, (SchedulerError, b.BackupError)) and error.args else None
    return value if isinstance(value, str) and value in CODES else "UNKNOWN"

def seal(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":"),
                                     allow_nan=False).encode()).hexdigest()

def instant(value):
    require(isinstance(value, str) and len(value) <= 40, "INPUT_INVALID")
    try:
        result = dt.datetime.fromisoformat(value)
        require(result.tzinfo is not None and result.utcoffset() is not None, "INPUT_INVALID")
        return result.astimezone(dt.timezone.utc).isoformat()
    except (ValueError, OverflowError):
        raise SchedulerError("INPUT_INVALID") from None


def valid_run(value):
    require(isinstance(value, str) and RUN.fullmatch(value), "INPUT_INVALID")
    try:
        dt.datetime.strptime(value[:16], "%Y%m%dT%H%M%SZ")
    except ValueError:
        raise SchedulerError("INPUT_INVALID") from None
    return value


def request_from(value):
    keys = {"run_id", "requested_at", "trigger", "timezone", "policy_approved", "overall_seconds"}
    require(type(value) is dict and set(value) == keys, "INPUT_INVALID")
    valid_run(value["run_id"])
    require(value["trigger"] in ("schedule", "manual"), "INPUT_INVALID")
    require(value["timezone"] is None or value["timezone"] == "Asia/Seoul", "TIMEZONE_MISMATCH")
    require(value["timezone"] is not None, "TIMEZONE_UNVERIFIED")
    require(type(value["policy_approved"]) is bool and value["policy_approved"], "POLICY_UNAPPROVED")
    number = value["overall_seconds"]
    require(type(number) in (int, float) and math.isfinite(number) and 0 < number <= 3600, "INPUT_INVALID")
    return {**value, "requested_at": instant(value["requested_at"])}

def posix_absolute(value):
    require(isinstance(value, str) and 1 <= len(value) <= 1024 and value.startswith("/")
            and not value.startswith("//") and not any(ord(c) < 32 or 127 <= ord(c) <= 159 or 0xD800 <= ord(c) <= 0xDFFF for c in value)
            and ".." not in PurePosixPath(value).parts and str(PurePosixPath(value)) == value,
            "SCHEDULE_INVALID")
    return value

def launchd_template(value):
    """Return disabled XML bytes only; no path access, environment lookup or registration."""
    require(type(value) is dict and set(value) == {
        "hour", "minute", "timezone", "account", "python", "script", "working_directory",
        "output_directory"}, "SCHEDULE_INVALID")
    require(type(value["hour"]) is int and value["hour"] == 2
            and type(value["minute"]) is int and value["minute"] == 30, "SCHEDULE_INVALID")
    require(value["timezone"] == "Asia/Seoul", "TIMEZONE_UNVERIFIED")
    require(isinstance(value["account"], str)
            and re.fullmatch(r"[a-z_][a-z0-9_-]{0,31}", value["account"])
            and value["account"] != "root", "SCHEDULE_INVALID")
    for key in ("python", "script", "working_directory", "output_directory"):
        posix_absolute(value[key])
    require(PurePosixPath(value["script"]).name == "backup_scheduler.py", "SCHEDULE_INVALID")
    # LaunchAgent runs as the installing user; account is an out-of-band precondition.
    return plistlib.dumps({
        "Label": "com.automationportal.backup.disabled",
        "Disabled": True, "RunAtLoad": False, "KeepAlive": False,
        "ProgramArguments": [value["python"], value["script"], "--scheduled-request"],
        "WorkingDirectory": value["working_directory"],
        "StartCalendarInterval": {"Hour": 2, "Minute": 30},
        "StandardOutPath": value["output_directory"] + "/backup-scheduler.jsonl",
        "StandardErrorPath": "/dev/null",
    }, fmt=plistlib.FMT_XML, sort_keys=True)

class RunRegistry:
    """Bounded in-process admission only, not a host lock or durable run ledger.

    Used IDs remain reserved for this registry lifetime. Unknown ownership is never
    cleared automatically. Operational create() retains its own BundleLock.
    """
    def __init__(self):
        self._mutex = threading.Lock()
        self.used = set()
        self.active = None

    def acquire(self, run_id, owner):
        valid_run(run_id)
        require(isinstance(owner, str) and HEX.fullmatch(owner), "INPUT_INVALID")
        with self._mutex:
            require(self.active is None, "BACKUP_ALREADY_RUNNING")
            require(run_id not in self.used, "RUN_ID_REUSED")
            require(len(self.used) < MAX_RUNS, "RUN_STATE_FULL")
            self.used.add(run_id)
            self.active = (run_id, owner)

    def check(self, run_id, owner):
        with self._mutex:
            require(self.active == (run_id, owner), "RUN_OWNERSHIP_UNKNOWN")

    def release(self, run_id, owner):
        with self._mutex:
            require(self.active == (run_id, owner), "RUN_OWNERSHIP_UNKNOWN")
            self.active = None

DEFAULT_REGISTRY = RunRegistry()

class SyntheticPostprocess:
    """Only mock stage outcomes; no compression, crypto or storage functions called."""
    def __init__(self):
        self.errors = {}
        self.durations = {}
        self.cancel_at = None
        self.calls = []
        self.failed = False

    def step(self, stage, runtime):
        try:
            require(not self.failed and len(self.calls) < len(POST)
                    and stage == POST[len(self.calls)], "STATE_TRANSITION_INVALID")
            self.calls.append(stage)
            duration = self.durations.get(stage, 0)
            require(type(duration) in (int, float) and math.isfinite(duration)
                    and 0 <= duration <= 3600, "INPUT_INVALID")
            runtime.now += duration
            if self.cancel_at == stage:
                raise SchedulerError("BACKUP_CANCELLED")
            if self.errors.get(stage):
                raise SchedulerError(FAILURES[stage])
        except (Exception, KeyboardInterrupt):
            self.failed = True
            raise

def template():
    return {"format": "f19-schedule-result-v1", "scope": "synthetic_only",
            "status": "blocked", "exit_code": 2, "run_id": None, "requested_at": None,
            "trigger": None, "stages": [], "failures": [], "events": [], "service": None,
            "retention": None, "api_downtime_seconds": None, "total_seconds": None,
            "simulated_success": False, "operational_execution": False,
            "local_complete": False, "consistency_verified": False,
            "external_verified": False, "restore_verified": False,
            "publication_authorized": False, "notification_sent": False,
            "delivery_verified": False, "state_persistence_verified": False,
            "license_review_complete": False, "event_generation_failed": False}

def _failure_event_value(run, occurred_at, stage, code, recovery):
    valid_run(run)
    require(isinstance(stage, str) and stage in STAGES
            and isinstance(code, str) and code in CODES and isinstance(recovery, str) and recovery in ("not_required", "recovered", "failed", "unverified"),
            "INPUT_INVALID")
    occurred_at = instant(occurred_at)
    return {"event_id": seal(["f19-failure-v1", run, stage, code]), "run_id": run,
            "occurred_at": occurred_at, "stage": stage, "code": code,
            "severity": "critical" if recovery in ("failed", "unverified") else "error",
            "service_recovery": recovery, "operator_attention_required": True,
            "notification_generated": True, "notification_sent": False,
            "delivery_verified": False}

def failure_event(run, occurred_at, stage, code, recovery):
    return _failure_event_value(run, occurred_at, stage, code, recovery)

def validate_event(event, run, occurred_at, stage, code, recovery):
    require(type(event) is dict
            and event == _failure_event_value(run, occurred_at, stage, code, recovery)
            and event["notification_generated"] is True
            and event["notification_sent"] is False
            and event["delivery_verified"] is False, "INPUT_INVALID")

def add_failure(result, stage, code):
    require(isinstance(stage, str) and stage in STAGES, "INPUT_INVALID")
    code = code if isinstance(code, str) and code in CODES else "UNKNOWN"
    item = {"stage": stage, "code": code}
    if item not in result["failures"]:
        result["failures"].append(item)

def events_for(result, recovery):
    # Only valid run identities are published. Bad input is never echoed.
    if result["run_id"] is not None:
        events = []
        for item in result["failures"]:
            args = (result["run_id"], result["requested_at"], item["stage"], item["code"], recovery)
            event = failure_event(*args)
            validate_event(event, *args)
            events.append(event)
        result["events"] = events

def simulate(request, *, runtime=None, postprocess=None, registry=None,
             budgets=None, retention_input=None):
    """Public fixture API. Cannot select service/source/storage paths or executables.

    Calls existing F19-3A stop/capture/finally/recovery with a private temporary
    journal. Postprocessing is mocked. Actual retention evaluation is reused.
    """
    result = template()
    stage, acquired = "preflight", False
    registry = DEFAULT_REGISTRY if registry is None else registry
    runtime = s.SyntheticRuntime() if runtime is None else runtime
    postprocess = SyntheticPostprocess() if postprocess is None else postprocess
    owner = None
    controller = journal = None
    started = None
    try:
        req = request_from(request)
        result.update(run_id=req["run_id"], requested_at=req["requested_at"], trigger=req["trigger"])
        require(type(registry) is RunRegistry and type(runtime) is s.SyntheticRuntime
                and type(postprocess) is SyntheticPostprocess, "INPUT_INVALID")
        require(type(runtime.events) is list and type(postprocess.calls) is list, "INPUT_INVALID")
        require(not runtime.events and not postprocess.calls and postprocess.failed is False,
                "SIMULATION_REUSED")
        owner = runtime.owner
        registry.acquire(req["run_id"], owner)
        acquired = True
        limits = dict(s.DEFAULT_BUDGETS if budgets is None else budgets)
        require(set(limits) == set(s.BUDGET_KEYS), "INPUT_INVALID")
        require(all(s.finite(v) and 0 < v <= 3600 for v in limits.values()), "TIME_INVALID")
        limits["overall"] = min(limits["overall"], req["overall_seconds"])
        controller = s.synthetic_controller(runtime, budgets=limits)
        started = controller.services.begin
        deadline = started + controller.services.budgets["overall"]
        result["stages"].append("preflight")
        with tempfile.TemporaryDirectory(prefix="f19-schedule-synthetic-") as scratch:
            root = Path(scratch)
            # Reuse RootGuard and journal. No BundleLock nesting and no user root.
            guard = b.RootGuard(root)
            journal = b.RunJournal(root, req["run_id"], guard)
            with b.Cancellation() as cancellation, b.pg.execution(cancellation.checkpoint):
                last = started
                def checkpoint():
                    nonlocal last
                    cancellation.checkpoint()
                    require(s.finite(runtime.now) and runtime.now >= last, "TIME_INVALID")
                    last = runtime.now
                    require(runtime.now < deadline, "BACKUP_TIMEOUT")
                stage = "capture"
                with controller.window({"scope": "synthetic_only"}, journal=journal):
                    registry.check(req["run_id"], owner)
                    controller.services.capture_result(database=True, documents=True)
                service = controller.services.result(
                    primary_error=journal.data["backup_error"], recovery_error=journal.data["recovery_error"])
                result["service"] = service
                require(service["simulated_success"], "SHUTDOWN_UNVERIFIED")
                for stage in POST:
                    registry.check(req["run_id"], owner)
                    checkpoint()
                    postprocess.step(stage, runtime)
                    checkpoint()
                    if stage == "retention":
                        require(type(retention_input) is dict and set(retention_input) ==
                                {"policy", "catalog", "now", "previous"}, "RETENTION_POLICY_UNCONFIRMED")
                        observed = r.timestamp(retention_input["now"])
                        begin = dt.datetime.fromisoformat(req["requested_at"])
                        require(begin <= observed <= begin + dt.timedelta(seconds=runtime.now - started),
                                "RETENTION_TIME_MISMATCH")
                        evaluated = r.plan(retention_input["policy"],
                                           adapter=r.SyntheticInventory(retention_input["catalog"]),
                                           now=retention_input["now"], previous=retention_input["previous"],
                                           simulate=True)
                        require(evaluated["status"] == "simulated_plan"
                                and evaluated["executable"] is False, "RETENTION_FAILED")
                        checkpoint()
                        result["retention"] = {"status": evaluated["status"], "executable": False,
                                               "deletion_performed": False}
                    result["stages"].append(stage)
                checkpoint()
        checkpoint()
        result.update(status="simulated_complete", exit_code=0, simulated_success=True)
    except (Exception, KeyboardInterrupt) as error:
        code = "BACKUP_CANCELLED" if isinstance(error, KeyboardInterrupt) else safe_code(error)
        if controller is not None:
            primary = journal.data["backup_error"] if journal is not None else None
            recovery = journal.data["recovery_error"] if journal is not None else None
            service = controller.services.result(primary_error=primary, recovery_error=recovery)
            result["service"] = service
            if service["backup_error"]:
                error_stage = {"API_STOP_FAILED": "stop", "API_STOP_TIMEOUT": "stop",
                               "SHUTDOWN_UNVERIFIED": "drain", "API_DRAIN_TIMEOUT": "drain",
                               "INITIAL_SERVICE_UNHEALTHY": "preflight",
                               "API_INITIALLY_STOPPED": "preflight"}.get(service["backup_error"], "capture")
                if (service["backup_error"] == "SHUTDOWN_UNVERIFIED"
                        and isinstance(runtime.proofs, dict)
                        and runtime.proofs.get("other_writers_fenced") is False):
                    error_stage = "writer_fencing"
                if service["backup_error"] == "BACKUP_TIMEOUT" and type(runtime.events) is list:
                    attempted = [v for v in runtime.events if v in ("preflight", "stop", "drain", "capture")]
                    if attempted:
                        error_stage = attempted[-1]
                add_failure(result, error_stage, service["backup_error"])
            if service["recovery_error"]:
                recovery_stage = "health" if "HEALTH" in service["recovery_error"] else "restart"
                add_failure(result, recovery_stage, service["recovery_error"])
            if not service["backup_error"] and not service["recovery_error"]:
                add_failure(result, stage, code)
        else:
            add_failure(result, stage, code)
        result.update(status="failed", exit_code=1)
    finally:
        if acquired:
            try:
                registry.release(result["run_id"], owner)
            except (Exception, KeyboardInterrupt):
                add_failure(result, "preflight", "RUN_OWNERSHIP_UNKNOWN")
                result.update(status="failed", exit_code=1, simulated_success=False)
        if journal is not None:
            result["api_downtime_seconds"] = journal.data["api_downtime_seconds"]
        if started is not None and s.finite(runtime.now) and runtime.now >= started:
            result["total_seconds"] = runtime.now - started
        if controller is not None:
            trace = runtime.events
            if (type(trace) is list and len(trace) <= len(s.STAGES)
                    and all(isinstance(v, str) and v in s.STAGES for v in trace)):
                result["stages"] = list(trace) + [v for v in result["stages"] if v in POST]
            else:
                result["stages"] = []
                add_failure(result, "preflight", "INPUT_INVALID")
                result.update(status="failed", exit_code=1, simulated_success=False)
        service = result["service"]
        recovery = ("failed" if service and service["recovery_error"] else
                    "recovered" if service and service["phase"] == "service_recovered" else
                    "unverified" if journal is not None and journal.data["stop_intent"] else "not_required")
        try:
            events_for(result, recovery)
        except (Exception, KeyboardInterrupt):
            result["events"] = []
            add_failure(result, "notification", "EVENT_GENERATION_FAILED")
            result.update(status="failed", exit_code=1, simulated_success=False,
                          event_generation_failed=True)
    return result


def validate_result(result):
    require(type(result) is dict and set(result) == set(template()), "INPUT_INVALID")
    require(result["format"] == "f19-schedule-result-v1"
            and result["scope"] in ("synthetic_only", "operational_blocked"), "INPUT_INVALID")
    expected = {"blocked": (2, False), "failed": (1, False), "simulated_complete": (0, True)}
    require(isinstance(result["status"], str) and result["status"] in expected, "INPUT_INVALID")
    require(type(result["exit_code"]) is int and type(result["simulated_success"]) is bool
            and (result["exit_code"], result["simulated_success"]) == expected[result["status"]],
            "INPUT_INVALID")
    require(all(result[key] is False for key in (
        "operational_execution", "local_complete", "consistency_verified", "external_verified",
        "restore_verified", "publication_authorized", "notification_sent", "delivery_verified",
        "state_persistence_verified", "license_review_complete")), "INPUT_INVALID")
    require(type(result["event_generation_failed"]) is bool, "INPUT_INVALID")
    if result["run_id"] is None:
        require(result["requested_at"] is None and result["trigger"] is None, "INPUT_INVALID")
    else:
        valid_run(result["run_id"])
        require(instant(result["requested_at"]) == result["requested_at"]
                and result["trigger"] in ("schedule", "manual"), "INPUT_INVALID")
    for name in ("api_downtime_seconds", "total_seconds"):
        require(result[name] is None or s.finite(result[name]), "INPUT_INVALID")
    require(type(result["stages"]) is list and len(result["stages"]) <= 12
            and all(isinstance(v, str) and v in STAGES for v in result["stages"]), "INPUT_INVALID")
    require(type(result["failures"]) is list and len(result["failures"]) <= 16, "INPUT_INVALID")
    seen = set()
    for item in result["failures"]:
        require(type(item) is dict and set(item) == {"stage", "code"}
                and isinstance(item["stage"], str) and item["stage"] in STAGES
                and isinstance(item["code"], str) and item["code"] in CODES, "INPUT_INVALID")
        pair = (item["stage"], item["code"])
        require(pair not in seen, "INPUT_INVALID")
        seen.add(pair)
    if result["service"] is not None:
        service = result["service"]
        keys = {"format", "scope", "phase", "simulated_success", "backup_error", "recovery_error",
                "transitions", "db_capture_simulated", "pdf_capture_simulated",
                "operational_evidence_verified", "consistency_verified", "publication_authorized",
                "notification_sent", "delivery_verified", "license_review_complete"}
        require(type(service) is dict and set(service) == keys
                and service["format"] == "f19-service-simulation-v1"
                and service["scope"] == "synthetic_only"
                and isinstance(service["phase"], str) and service["phase"] in s.TRANSITIONS,
                "INPUT_INVALID")
        for key in ("simulated_success", "db_capture_simulated", "pdf_capture_simulated"):
            require(type(service[key]) is bool, "INPUT_INVALID")
        require(all(service[key] is False for key in (
            "operational_evidence_verified", "consistency_verified", "publication_authorized",
            "notification_sent", "delivery_verified", "license_review_complete")), "INPUT_INVALID")
        for key in ("backup_error", "recovery_error"):
            require(service[key] is None or isinstance(service[key], str)
                    and service[key] in s.SAFE_ERRORS | {"UNKNOWN"}, "INPUT_INVALID")
        require(type(service["transitions"]) is list and len(service["transitions"]) <= 10,
                "INPUT_INVALID")
        phase = "not_started"
        for nxt in service["transitions"]:
            require(isinstance(nxt, str) and nxt in s.TRANSITIONS[phase], "INPUT_INVALID")
            phase = nxt
        require(phase == service["phase"], "INPUT_INVALID")
        if service["simulated_success"]:
            require(phase == "service_recovered" and service["db_capture_simulated"]
                    and service["pdf_capture_simulated"] and not service["backup_error"]
                    and not service["recovery_error"], "INPUT_INVALID")
    if result["retention"] is not None:
        require(result["retention"] == {"status": "simulated_plan", "executable": False,
                                       "deletion_performed": False}
                and result["retention"]["executable"] is False
                and result["retention"]["deletion_performed"] is False, "INPUT_INVALID")
    require(type(result["events"]) is list and len(result["events"]) <= 16, "INPUT_INVALID")
    event_ids = set()
    for event in result["events"]:
        require(type(event) is dict and isinstance(event.get("service_recovery"), str),
                "INPUT_INVALID")
        require(result["run_id"] is not None
                and isinstance(event.get("stage"), str) and isinstance(event.get("code"), str)
                and (event["stage"], event["code"]) in seen,
                "INPUT_INVALID")
        validate_event(event, result["run_id"], result["requested_at"], event["stage"],
                       event["code"], event["service_recovery"])
        require(event["event_id"] not in event_ids, "INPUT_INVALID")
        event_ids.add(event["event_id"])
    expected_events = len(result["failures"]) if result["run_id"] and not result["event_generation_failed"] else 0
    require(len(result["events"]) == expected_events, "INPUT_INVALID")
    if result["simulated_success"]:
        require(s.finite(result["total_seconds"]) and s.finite(result["api_downtime_seconds"])
                and result["total_seconds"] >= result["api_downtime_seconds"], "INPUT_INVALID")
        require(not result["failures"] and not result["events"] and not result["event_generation_failed"]
                and result["stages"] == list(s.STAGES) + list(POST)
                and result["service"] is not None and result["service"]["simulated_success"] is True
                and result["retention"] is not None, "INPUT_INVALID")
    if result["status"] == "failed":
        require(bool(result["failures"]), "INPUT_INVALID")
    if result["event_generation_failed"]:
        require(result["status"] == "failed" and not result["events"]
                and ("notification", "EVENT_GENERATION_FAILED") in seen, "INPUT_INVALID")
    if result["scope"] == "operational_blocked":
        require(result["status"] == "blocked" and result["run_id"] is None
                and not result["stages"] and not result["events"] and result["service"] is None
                and result["retention"] is None, "INPUT_INVALID")


def render(result):
    validate_result(result)
    raw = json.dumps(result, ensure_ascii=False, allow_nan=False, separators=(",", ":"))
    require(len(raw.encode()) <= MAX_OUTPUT, "INPUT_INVALID")
    return raw

def operational_request():
    result = template()
    result.update(scope="operational_blocked")
    add_failure(result, "preflight", "CONSISTENCY_ADAPTER_UNAVAILABLE")
    add_failure(result, "preflight", "STORAGE_ADAPTER_UNAVAILABLE")
    return result

class SafeParser(argparse.ArgumentParser):
    def error(self, message):
        raise SchedulerError("INPUT_INVALID")

def main(argv=None):
    # Even a manually registered template can only print a fixed blocked result.
    # No simulation CLI or arbitrary configuration/path loading is exposed.
    parser = SafeParser(add_help=False)
    parser.add_argument("--scheduled-request", action="store_true")
    try:
        parser.parse_args(argv)
    except (SystemExit, SchedulerError):
        print(render(operational_request()))
        return 2
    print(render(operational_request()))
    return 2

if __name__ == "__main__":
    raise SystemExit(main())

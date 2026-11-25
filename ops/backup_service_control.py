"""Synthetic-only F19 service evidence adapter; no Docker, HTTP or DB transport.

Reuse backup.APIStopController for stop/capture/finally/recovery choreography.
This module cannot construct an operational adapter. Fixture evidence is neither
authenticated nor sufficient for operating a service or publishing a real backup.
"""
import copy
import contextlib
import hashlib
import functools
import importlib.util
import json
import math
from pathlib import Path

_spec = importlib.util.spec_from_file_location("f19_service_backup", Path(__file__).with_name("backup.py"))
b = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(b)

HEX = b.HEX
STAGES = ("preflight", "stop", "drain", "capture", "restart", "health")
BUDGET_KEYS = ("overall", "stop", "drain", "capture", "recovery", "restart", "health")
# Synthetic test budgets only. These do not prescribe production shutdown times.
DEFAULT_BUDGETS = dict(overall=60, stop=10, drain=10, capture=20, recovery=20, restart=10, health=10)
PROOFS = ("http_drained", "background_drained", "policy_verified", "db_recorded",
          "transactions_closed", "files_complete", "writers_complete", "other_writers_fenced")
SNAPSHOT_KEYS = {"project", "service", "container", "created", "started", "finished",
                 "restarts", "state", "healthy", "epoch"}
TRANSITIONS = {
    "not_started": {"preflight_checked"},
    "preflight_checked": {"stop_requested"},
    "stop_requested": {"drain_pending", "restart_required"},
    "drain_pending": {"drain_verified", "restart_required"},
    "drain_verified": {"backup_in_progress", "restart_required"},
    "backup_in_progress": {"restart_required"},
    "restart_required": {"restart_requested"},
    "restart_requested": {"health_pending"},
    "health_pending": {"service_recovered"},
    "service_recovered": set(),
}
SAFE_ERRORS = {"API_INITIAL_STATE_UNKNOWN", "API_INITIALLY_STOPPED", "INITIAL_SERVICE_UNHEALTHY",
               "SERVICE_IDENTITY_CHANGED", "STOP_OWNERSHIP_UNKNOWN", "SHUTDOWN_UNVERIFIED",
               "CONSISTENCY_LOST", "BACKUP_CANCELLED", "JOURNAL_WRITE_FAILED", "SIMULATION_INVALID",
               "STATE_TRANSITION_INVALID", "SERVICE_CONTROL_DISABLED", "CONSISTENCY_ADAPTER_UNAVAILABLE",
               "API_STOP_FAILED", "API_STOP_TIMEOUT", "API_DRAIN_TIMEOUT", "BACKUP_TIMEOUT",
               "API_RESTART_FAILED", "API_RESTART_TIMEOUT", "API_HEALTHCHECK_FAILED",
               "API_HEALTHCHECK_TIMEOUT", "API_RECOVERY_TIMEOUT", "TIME_INVALID",
               "DB_BACKUP_FAILED", "PDF_BACKUP_FAILED", "PUBLICATION_BLOCKED", "API_RESTART_RESPONSE_LOST", "BACKUP_AND_RECOVERY_FAILED",
               "API_STOP_NOT_ACCEPTED", "CANCELLATION_CONTROL_REQUIRED"}


def fail(code):
    b.fail(code)


def finite(value):
    return type(value) in (int, float) and 0 <= value <= 1e9 and math.isfinite(value)


def digest(value):
    return hashlib.sha256(json.dumps(value, sort_keys=True, separators=(",", ":")).encode()).hexdigest()


def identity(value):
    return tuple(value[k] for k in ("project", "service", "container", "created", "started", "restarts", "epoch"))


def snapshot(value, service):
    if not isinstance(value, dict) or set(value) != SNAPSHOT_KEYS:
        fail("SERVICE_IDENTITY_CHANGED")
    if (value["service"] != service or not all(isinstance(value[k], str) and HEX.fullmatch(value[k])
                                              for k in ("project", "container"))
            or not finite(value["created"]) or not finite(value["started"])
            or value["created"] > value["started"]
            or type(value["restarts"]) is not int or not 0 <= value["restarts"] <= 1000000
            or type(value["epoch"]) is not int or not 0 <= value["epoch"] <= 1000000
            or value["state"] not in ("running", "exited", "restarting", "unknown")
            or type(value["healthy"]) is not bool):
        fail("SERVICE_IDENTITY_CHANGED")
    if value["finished"] is not None and (not finite(value["finished"]) or value["finished"] < value["started"]):
        fail("SERVICE_IDENTITY_CHANGED")
    return copy.deepcopy(value)


class ObservedDict(dict):
    """Fixture mutations leave a bounded counter even when values are restored."""
    def __init__(self, runtime, domain, value):
        dict.__init__(self, value)
        self.runtime, self.domain = runtime, domain

    def __deepcopy__(self, memo):
        return copy.deepcopy(dict(self), memo)

    def __setitem__(self, key, value):
        if key not in self or self[key] != value:
            self.runtime._touch(self.domain)
        dict.__setitem__(self, key, value)

    def __delitem__(self, key):
        self.runtime._touch(self.domain)
        dict.__delitem__(self, key)

    def update(self, *args, **kwargs):
        for key, value in dict(*args, **kwargs).items():
            self[key] = value

    def clear(self):
        for key in list(self):
            del self[key]

    def pop(self, key, *default):
        if key in self:
            value = self[key]
            del self[key]
            return value
        return dict.pop(self, key, *default)

    def popitem(self):
        if not self:
            raise KeyError()
        key = next(reversed(self))
        return key, self.pop(key)

    def setdefault(self, key, default=None):
        if key not in self:
            self[key] = default
        return self[key]

    def __ior__(self, other):
        self.update(other)
        return self


class SyntheticRuntime:
    """In-memory fixture, deliberately has no process, shell, URL or path input.

    epoch is a synthetic continuous-history token. A real adapter would need an
    independently trustworthy fence/event history; endpoint polling is not proof.
    """
    def __setattr__(self, name, value):
        domains = {"api": "api", "db": "db", "proofs": "proofs", "drain_context": "proofs",
                   "owner": "owner", "owner_valid": "owner", "busy": "owner", "stop_owner": "owner",
                   "evidence_age": "proofs", "evidence_future": "proofs", "oom": "proofs",
                   "forced": "proofs", "timeout": "proofs", "scope": "proofs"}
        if "_history" in self.__dict__ and name in domains:
            domain = domains[name]
            if name in self.__dict__ and self.__dict__[name] != value:
                self._touch(domain)
            if isinstance(value, dict):
                value = ObservedDict(self, domain, value)
        object.__setattr__(self, name, value)

    def _touch(self, domain):
        if self._history[domain] >= 1000000:
            fail("SIMULATION_INVALID")
        self._history[domain] += 1

    def __init__(self):
        self._history = dict.fromkeys(("api", "db", "proofs", "owner"), 0)
        self.now = 100.0
        self.owner = "a" * 64
        self.owner_valid = True
        self.busy = False
        self.api = self._service("api", "1" * 64)
        self.db = self._service("db", "2" * 64)
        self.proofs = dict.fromkeys(PROOFS, True)
        self.scope = "synthetic_only"
        self.evidence_age = 0.0
        self.evidence_future = False
        self.exit_code = 143
        self.oom = False
        self.forced = False
        self.timeout = False
        self.stop_owner = None
        self.durations = {}
        self.errors = {}
        self.cancel_at = None
        self.events = []
        self.health = "healthy"
        self.health_origin = False
        self.health_binding = True
        self.health_service = "api"
        self.health_context = None
        self.drain_context = None

    @staticmethod
    def _service(service, container):
        return dict(project="3" * 64, service=service, container=container, created=1.0,
                    started=2.0, finished=None, restarts=0, state="running", healthy=True, epoch=0)

    def step(self, stage, *, recovery=False):
        if stage not in STAGES or len(self.events) >= 128:
            fail("SIMULATION_INVALID")
        self.events.append(stage)
        duration = self.durations.get(stage, 0.0)
        if not finite(duration):
            fail("TIME_INVALID")
        self.now += duration
        if not recovery and self.cancel_at == stage:
            fail("BACKUP_CANCELLED")
        error = self.errors.get(stage)
        if error and error not in ("response_lost", "receipt_lost"):
            fail(error if error in SAFE_ERRORS else "SIMULATION_INVALID")

    def replace(self, service):
        if service not in ("api", "db"):
            fail("SIMULATION_INVALID")
        item = getattr(self, service)
        item["container"] = digest(item)
        item["epoch"] += 1

    def interrupt_interval(self):
        # Even if endpoint state is restored, an intervening writer/restart is visible.
        self.api["epoch"] += 1


def evidence_entry(method):
    """Preserve safe primary/recovery errors even before the old journal try block."""
    @functools.wraps(method)
    def wrapped(self, *args, **kwargs):
        try:
            if method.__name__ in ("initial_api", "request_api_stop", "shutdown_result",
                                   "api_still_stopped", "capture_result") and self.primary_failure:
                fail("STATE_TRANSITION_INVALID")
            if method.__name__ in ("restart_api", "api_healthy") and self.recovery_failure:
                fail("STATE_TRANSITION_INVALID")
            return method(self, *args, **kwargs)
        except Exception as error:
            code = error.args[0] if isinstance(error, b.BackupError) and error.args else "UNKNOWN"
            code = code if isinstance(code, str) and code in SAFE_ERRORS else "UNKNOWN"
            field = "recovery_failure" if self.phase in ("restart_required", "restart_requested", "health_pending") else "primary_failure"
            if getattr(self, field) is None:
                setattr(self, field, code)
            raise b.BackupError(code) from None
    return wrapped


class SyntheticServiceControl(b.ServiceControl):
    """Strict bridge to the existing F19 protocol, usable only with fixture cfg."""
    def __init__(self, runtime, *, budgets=None):
        if type(runtime) is not SyntheticRuntime:
            fail("SERVICE_CONTROL_DISABLED")
        self.runtime = runtime
        self.budgets = copy.deepcopy(DEFAULT_BUDGETS if budgets is None else budgets)
        if (not isinstance(self.budgets, dict) or set(self.budgets) != set(BUDGET_KEYS)
                or any(not finite(v) or v <= 0 or v > 3600 for v in self.budgets.values())):
            fail("TIME_INVALID")
        self.phase = "not_started"
        self.trace = []
        self.last = self._now()
        self.begin = self.last
        self.recovery_begin = None
        self.api_before = self.db_before = self.api_after = None
        self.run = self.owner = None
        self.receipt = None
        self.stop_at = None
        self.capture_started = None
        self.db_complete = self.pdf_complete = False
        self.reused = False
        self.primary_failure = self.recovery_failure = None
        self.expected_history = dict(runtime._history)
        self.stop_claim = None
        self.drain_binding = None
        self.capture_attempted = False
        self.window_complete = False

    def _now(self):
        value = self.runtime.now
        if not finite(value) or (hasattr(self, "last") and value < self.last):
            fail("TIME_INVALID")
        self.last = value
        return value

    def _cfg(self, cfg):
        if type(cfg) is not dict or cfg != {"scope": "synthetic_only"} or self.runtime.scope != "synthetic_only":
            fail("SERVICE_CONTROL_DISABLED")

    def transition(self, phase):
        if (not isinstance(phase, str) or self.recovery_failure or (self.primary_failure and phase not in
                ("restart_required", "restart_requested", "health_pending", "service_recovered"))
                or phase not in TRANSITIONS.get(self.phase, set())):
            fail("STATE_TRANSITION_INVALID")
        self.phase = phase
        self.trace.append(phase)

    def _ownership(self):
        if (self.runtime.owner_valid is not True or self.runtime.busy is not False or self.owner != self.runtime.owner
                or self.runtime._history["owner"] != self.expected_history["owner"]):
            fail("STOP_OWNERSHIP_UNKNOWN")

    def _same(self, service, expected):
        actual = snapshot(getattr(self.runtime, service), service)
        if (identity(actual) != identity(expected)
                or self.runtime._history[service] != self.expected_history[service]):
            fail("SERVICE_IDENTITY_CHANGED")
        return actual

    def _step(self, stage, *, recovery=False, timeout=None):
        start = self._now()
        if recovery and self.recovery_begin is None:
            self.recovery_begin = start
        if recovery:
            if start - self.recovery_begin >= self.budgets["recovery"]:
                fail("API_RECOVERY_TIMEOUT")
        elif start - self.begin >= self.budgets["overall"]:
            fail("BACKUP_TIMEOUT")
        self.runtime.step(stage, recovery=recovery)
        end = self._now()
        limit = self.budgets[stage] if stage in self.budgets else self.budgets["overall"]
        if timeout is not None:
            if not finite(timeout) or timeout <= 0:
                fail("TIME_INVALID")
            limit = min(limit, timeout)
        code = {"stop": "API_STOP_TIMEOUT", "drain": "API_DRAIN_TIMEOUT", "capture": "BACKUP_TIMEOUT",
                "restart": "API_RESTART_TIMEOUT", "health": "API_HEALTHCHECK_TIMEOUT"}.get(stage, "BACKUP_TIMEOUT")
        if end - start >= limit:
            fail(code)
        if recovery:
            if end - self.recovery_begin >= self.budgets["recovery"]:
                fail("API_RECOVERY_TIMEOUT")
        elif end - self.begin >= self.budgets["overall"]:
            fail("BACKUP_TIMEOUT")

    @evidence_entry
    def initial_api(self, cfg):
        self._cfg(cfg)
        if self.phase != "not_started":
            self.reused = True
            fail("STATE_TRANSITION_INVALID")
        self.owner = self.runtime.owner
        if not isinstance(self.owner, str) or not HEX.fullmatch(self.owner):
            fail("STOP_OWNERSHIP_UNKNOWN")
        self._ownership()
        self._step("preflight")
        self.api_before = snapshot(self.runtime.api, "api")
        self.db_before = snapshot(self.runtime.db, "db")
        if self.api_before["project"] != self.db_before["project"]:
            fail("SERVICE_IDENTITY_CHANGED")
        if (self.api_before["state"] in ("unknown", "restarting") or self.api_before["started"] > self._now()
                or self.db_before["started"] > self._now()):
            fail("API_INITIAL_STATE_UNKNOWN")
        self.transition("preflight_checked")
        return {"api_id": self.api_before["container"], "running": self.api_before["state"] == "running",
                "healthy": self.api_before["healthy"] and self.api_before["state"] == "running"}

    @evidence_entry
    def postgres_running(self, cfg):
        self._cfg(cfg)
        self._ownership()
        self._now()
        db = self._same("db", self.db_before)
        return db["state"] == "running" and db["healthy"] and db["finished"] is None

    @evidence_entry
    def request_api_stop(self, cfg, api_id, run_id):
        self._cfg(cfg)
        self._ownership()
        current = self._same("api", self.api_before)
        if (self.phase != "preflight_checked" or api_id != current["container"]
                or not isinstance(run_id, str) or not b.ID.fullmatch(run_id)
                or current["state"] != "running" or not current["healthy"] or current["finished"] is not None
                or self.runtime.stop_owner is not None):
            fail("STOP_OWNERSHIP_UNKNOWN")
        self.run = run_id
        self.transition("stop_requested")
        # Claim is before the request. Reconciliation distinguishes no side effect
        # from an owned stop after a lost response. Never infer ownership from exit.
        self.receipt = {"api_id": api_id, "run_id": run_id, "owned": False, "unchanged": True}
        if self.runtime.errors.get("stop") not in (None, "response_lost", "receipt_lost"):
            self._step("stop")
        self._same("api", self.api_before)
        self._ownership()
        if self._now() - self.begin >= self.budgets["overall"]:
            fail("BACKUP_TIMEOUT")
        self._apply_stop()
        self._step("stop")
        self._owned_stopped(cfg, self.receipt)
        if self.runtime.errors.get("stop") == "receipt_lost":
            self.receipt = None
            fail("API_STOP_FAILED")
        if self.runtime.errors.get("stop") == "response_lost":
            fail("API_STOP_FAILED")
        return copy.deepcopy(self.receipt)

    def _apply_stop(self):
        self.stop_at = self._now()
        self.runtime.stop_owner = (self.owner, self.run)
        self.runtime.api.update(state="exited", healthy=False, finished=self.stop_at)
        self.stop_claim = {"api_id": self.api_before["container"], "run_id": self.run,
                           "owned": True, "unchanged": False}
        self.receipt = copy.deepcopy(self.stop_claim)
        self.drain_binding = {"scope": "synthetic_only", "run": self.run, "owner": self.owner,
                              "api": digest(self.api_before), "db": digest(self.db_before),
                              "stop_at": self.stop_at}
        self.runtime.drain_context = copy.deepcopy(self.drain_binding)
        self.expected_history.update(self.runtime._history)
        self.transition("drain_pending")

    def _owned_stopped(self, cfg, receipt):
        self._cfg(cfg)
        self._ownership()
        if not self.stop_claim or receipt != self.stop_claim or self.runtime.stop_owner != (self.owner, self.run):
            fail("STOP_OWNERSHIP_UNKNOWN")
        value = self._same("api", self.api_before)
        if value["state"] != "exited" or value["finished"] != self.stop_at:
            fail("STOP_OWNERSHIP_UNKNOWN")

    @evidence_entry
    def stop_receipt(self, cfg, api_id, run_id, *, timeout):
        self._cfg(cfg)
        self._ownership()
        self._now()
        if not finite(timeout) or timeout <= 0:
            fail("STOP_OWNERSHIP_UNKNOWN")
        if self.stop_claim is not None:
            self.receipt = copy.deepcopy(self.stop_claim)
        if not self.receipt:
            fail("STOP_OWNERSHIP_UNKNOWN")
        if api_id != self.receipt["api_id"] or run_id != self.run:
            fail("STOP_OWNERSHIP_UNKNOWN")
        self._same("api", self.api_before)
        if self.receipt["owned"]:
            self._owned_stopped(cfg, self.receipt)
        elif self.runtime.api["state"] != "running" or self.runtime.stop_owner is not None:
            fail("STOP_OWNERSHIP_UNKNOWN")
        return copy.deepcopy(self.receipt)

    @evidence_entry
    def shutdown_result(self, cfg, receipt):
        self._owned_stopped(cfg, receipt)
        if self.phase != "drain_pending":
            fail("STATE_TRANSITION_INVALID")
        self._step("drain")
        self._owned_stopped(cfg, receipt)
        if (self.runtime.drain_context != self.drain_binding
                or self.runtime._history["proofs"] != self.expected_history["proofs"]):
            fail("SHUTDOWN_UNVERIFIED")
        if (not isinstance(self.runtime.proofs, dict) or set(self.runtime.proofs) != set(PROOFS)
                or any(self.runtime.proofs[k] is not True for k in PROOFS)
                or not finite(self.runtime.evidence_age) or self.runtime.evidence_age != 0
                or self.runtime.evidence_future is not False
                or type(self.runtime.exit_code) is not int or self.runtime.exit_code not in (0, 143)
                or self.runtime.oom is not False or self.runtime.forced is not False
                or self.runtime.timeout is not False):
            fail("SHUTDOWN_UNVERIFIED")
        if not self.postgres_running(cfg):
            fail("CONSISTENCY_LOST")
        self.transition("drain_verified")
        evidence = digest({"scope": "synthetic_only", "api": self.api_before, "db": self.db_before,
                           "run": self.run, "owner": self.owner, "stop": self.stop_at})
        return dict(state="exited", exit_code=self.runtime.exit_code, oom_killed=False, forced=False,
                    reason="requested_sigterm", policy_verified=True, http_drained=True,
                    background_drained=True, other_writers_fenced=True, evidence_id=evidence)

    @evidence_entry
    def api_still_stopped(self, cfg, receipt):
        self._owned_stopped(cfg, receipt)
        now = self._now()
        if now - self.begin >= self.budgets["overall"]:
            fail("BACKUP_TIMEOUT")
        if (not isinstance(self.runtime.proofs, dict) or set(self.runtime.proofs) != set(PROOFS)
                or self.runtime.drain_context != self.drain_binding
                or self.runtime._history["proofs"] != self.expected_history["proofs"]
                or not finite(self.runtime.evidence_age) or self.runtime.evidence_age != 0
                or self.runtime.evidence_future is not False
                or any(self.runtime.proofs.get(k) is not True for k in PROOFS)
                or self.runtime.scope != "synthetic_only" or self.runtime.timeout is not False
                or self.runtime.forced is not False or self.runtime.oom is not False):
            fail("CONSISTENCY_LOST")
        if self.phase == "drain_verified":
            self.transition("backup_in_progress")
            self.capture_started = now
        elif self.phase != "backup_in_progress":
            fail("STATE_TRANSITION_INVALID")
        if now - self.capture_started >= self.budgets["capture"]:
            fail("BACKUP_TIMEOUT")
        return True

    @evidence_entry
    def capture_result(self, *, database, documents):
        if (self.phase != "backup_in_progress" or self.capture_attempted
                or type(database) is not bool or type(documents) is not bool):
            fail("STATE_TRANSITION_INVALID")
        self.capture_attempted = True
        self._step("capture")
        self.api_still_stopped({"scope": "synthetic_only"}, self.receipt)
        if not self.postgres_running({"scope": "synthetic_only"}):
            fail("CONSISTENCY_LOST")
        self.db_complete, self.pdf_complete = database, documents
        if not database:
            fail("DB_BACKUP_FAILED")
        if not documents:
            fail("PDF_BACKUP_FAILED")

    @evidence_entry
    def restart_api(self, cfg, receipt, *, timeout):
        self._owned_stopped(cfg, receipt)
        if self.phase not in ("stop_requested", "drain_pending", "drain_verified", "backup_in_progress"):
            fail("STATE_TRANSITION_INVALID")
        self.transition("restart_required")
        self.transition("restart_requested")
        self._step("restart", recovery=True, timeout=timeout)
        self._owned_stopped(cfg, receipt)
        self.runtime.api.update(state="running", healthy=False, started=self._now(), finished=None)
        self.expected_history["api"] = self.runtime._history["api"]
        self.api_after = snapshot(self.runtime.api, "api")
        self.transition("health_pending")
        if self.runtime.errors.get("restart") == "response_lost":
            fail("API_RESTART_RESPONSE_LOST")
        return True

    @evidence_entry
    def api_healthy(self, cfg, receipt, *, timeout):
        self._cfg(cfg)
        self._ownership()
        if self.phase != "health_pending" or receipt != self.receipt:
            fail("STOP_OWNERSHIP_UNKNOWN")
        self._step("health", recovery=True, timeout=timeout)
        self._ownership()
        value = self._same("api", self.api_after)
        observation = self.runtime.health_context
        if observation is None:
            observation = {"scope": "synthetic_only", "service": self.runtime.health_service,
                           "container": value["container"], "run": self.run, "observed_at": self._now(),
                           "origin_verified": self.runtime.health_origin,
                           "container_response_association": ("stable_local_binding" if self.runtime.health_binding is True
                                                              else "unverified")}
        if (not isinstance(observation, dict) or set(observation) !=
                {"scope", "service", "container", "run", "observed_at", "origin_verified",
                 "container_response_association"}
                or observation["scope"] != "synthetic_only" or observation["service"] != "api"
                or observation["container"] != self.api_after["container"] or observation["run"] != self.run
                or not finite(observation["observed_at"]) or observation["observed_at"] != self._now()
                or type(observation["origin_verified"]) is not bool
                or observation["container_response_association"] not in ("stable_local_binding", "unverified")
                or not (observation["origin_verified"] or
                        observation["container_response_association"] == "stable_local_binding")):
            fail("API_HEALTHCHECK_FAILED")
        if (value["state"] != "running" or value["finished"] is not None
                or self.runtime.stop_owner != (self.owner, self.run) or not self.postgres_running(cfg)
                or self.runtime.health != "healthy"):
            fail("API_HEALTHCHECK_FAILED")
        self.runtime.api["healthy"] = True
        self.expected_history["api"] = self.runtime._history["api"]
        self.transition("service_recovered")
        return True

    def result(self, *, primary_error=None, recovery_error=None):
        # Never expose fixture identifiers, exception text, cfg, paths or raw evidence.
        safe = lambda code: code if isinstance(code, str) and code in SAFE_ERRORS else ("UNKNOWN" if code else None)
        primary_error = primary_error or self.primary_failure
        recovery_error = recovery_error or self.recovery_failure
        ok = self.window_complete and self.phase == "service_recovered" and self.db_complete and self.pdf_complete and not primary_error and not recovery_error and not self.reused
        return {"format": "f19-service-simulation-v1", "scope": "synthetic_only", "phase": self.phase,
                "simulated_success": ok, "backup_error": safe(primary_error), "recovery_error": safe(recovery_error),
                "transitions": list(self.trace), "db_capture_simulated": self.db_complete,
                "pdf_capture_simulated": self.pdf_complete, "operational_evidence_verified": False,
                "consistency_verified": False, "publication_authorized": False,
                "notification_sent": False, "delivery_verified": False, "license_review_complete": False}


class SyntheticController(b.APIStopController):
    """Only record the existing controller outcome; do not duplicate choreography."""
    @contextlib.contextmanager
    def window(self, cfg, *, journal):
        self.services.window_complete = False
        try:
            with super().window(cfg, journal=journal) as lease:
                yield lease
        except BaseException as error:
            if not self.services.primary_failure and not self.services.recovery_failure:
                code = error.args[0] if isinstance(error, b.BackupError) and error.args else "UNKNOWN"
                self.services.primary_failure = code if isinstance(code, str) and code in SAFE_ERRORS else "UNKNOWN"
            if isinstance(error, Exception):
                code = error.args[0] if isinstance(error, b.BackupError) and error.args else "UNKNOWN"
                raise b.BackupError(code if isinstance(code, str) and code in SAFE_ERRORS else "UNKNOWN") from None
            raise
        else:
            self.services.window_complete = True


def synthetic_controller(runtime, *, budgets=None):
    services = SyntheticServiceControl(runtime, budgets=budgets)
    return SyntheticController(services, clock=lambda: runtime.now)


def operational_controller(*args, **kwargs):
    fail("CONSISTENCY_ADAPTER_UNAVAILABLE")


def main(argv=None):
    print(json.dumps({"error": "CONSISTENCY_ADAPTER_UNAVAILABLE", "operational_evidence_verified": False}))
    return 2


if __name__ == "__main__":
    raise SystemExit(main())

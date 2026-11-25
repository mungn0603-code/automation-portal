"""Read-only local Compose health probes; no service lifecycle operations."""
from __future__ import annotations

import argparse
import dataclasses
import datetime as dt
import http.client
import io
from html.parser import HTMLParser
import json
import os
from pathlib import Path
import re
import signal
import stat
import socket
import ssl
import subprocess
import threading
import time

SCHEMA_VERSION = 1
BODY_LIMIT = 65536
OUTPUT_LIMIT = 131072
EXIT_CODES = {"healthy": 0, "unhealthy": 1, "unknown": 2, "degraded": 3}
STATUSES = {"healthy", "degraded", "unhealthy", "unknown", "disabled", "not_checked"}
SERVICES = ("db", "api", "web", "nlp", "edge")
PROJECT = re.compile(r"[a-z0-9][a-z0-9_-]{0,62}\Z")
ID = re.compile(r"[0-9a-f]{64}\Z")
DOCKER_SELECTORS = ("DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_TLS_VERIFY", "DOCKER_CERT_PATH")


def reject_remote_path(value):
    # Reject UNC/network and Windows device namespaces before any filesystem access.
    if not isinstance(value, (str, os.PathLike)):
        raise ProbeError("CONFIG_INVALID")
    text = os.fspath(value)
    if text.startswith(("//", "\\\\")):
        raise ProbeError("CONFIG_INVALID")


class ProbeError(Exception):
    """Only fixed reason codes, never raw subprocess/HTTP exceptions."""


@dataclasses.dataclass(frozen=True)
class Config:
    project: str
    base_path: str = "/"
    access_mode: str = "direct"
    api_port: int | None = None
    web_port: int | None = None
    db_sql: bool = True
    nlp_enabled: bool = False
    nlp_required: bool = False
    nlp_expected_fingerprint: str | None = None
    nlp_startup_grace_seconds: int | None = None
    edge_enabled: bool = False
    edge_required: bool = False
    edge_project: str | None = None
    edge_port: int | None = None
    edge_server_name: str | None = None
    edge_ca_file: str | None = None
    timeout_seconds: int = 3
    deadline_seconds: int = 45

    @classmethod
    def parse(cls, value):
        if not isinstance(value, dict) or set(value) - {f.name for f in dataclasses.fields(cls)}:
            raise ProbeError("CONFIG_INVALID")
        try:
            cfg = cls(**value)
        except TypeError:
            raise ProbeError("CONFIG_INVALID") from None
        if not isinstance(cfg.project, str) or not PROJECT.fullmatch(cfg.project):
            raise ProbeError("PROJECT_INVALID")
        if cfg.base_path not in ("/", "/portal/") or cfg.access_mode not in ("direct", "edge"):
            raise ProbeError("ROUTE_INVALID")
        for name in ("db_sql", "nlp_enabled", "nlp_required", "edge_enabled", "edge_required"):
            if type(getattr(cfg, name)) is not bool:
                raise ProbeError("CONFIG_INVALID")
        for name in ("api_port", "web_port", "edge_port"):
            port = getattr(cfg, name)
            if port is not None and (type(port) is not int or not 1 <= port <= 65535):
                raise ProbeError("PORT_INVALID")
        for name, low, high in (("timeout_seconds", 1, 10), ("deadline_seconds", 1, 120)):
            item = getattr(cfg, name)
            if type(item) is not int or not low <= item <= high:
                raise ProbeError("TIMEOUT_INVALID")
        if cfg.nlp_required and not cfg.nlp_enabled or cfg.edge_required and not cfg.edge_enabled:
            raise ProbeError("REQUIRED_DISABLED")
        grace = cfg.nlp_startup_grace_seconds
        if cfg.nlp_enabled and (type(grace) is not int or not 1 <= grace <= 7200):
            raise ProbeError("NLP_GRACE_REQUIRED")
        fingerprint = cfg.nlp_expected_fingerprint
        if fingerprint is not None and (
                not cfg.nlp_enabled or not isinstance(fingerprint, str)
                or not re.fullmatch(r"[A-Za-z0-9_.:-]{1,128}", fingerprint)):
            raise ProbeError("CONFIG_INVALID")
        if cfg.edge_enabled:
            if (not isinstance(cfg.edge_project, str)
                    or not PROJECT.fullmatch(cfg.edge_project) or cfg.edge_project == cfg.project):
                raise ProbeError("EDGE_PROJECT_INVALID")
            host = cfg.edge_server_name
            if (not isinstance(host, str) or len(host) > 253
                    or not all(re.fullmatch(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?", x)
                               for x in host.split("."))):
                raise ProbeError("TLS_NAME_INVALID")
        if cfg.access_mode == "edge" and not cfg.edge_enabled:
            raise ProbeError("EDGE_REQUIRED_FOR_ROUTE")
        if cfg.edge_ca_file is not None:
            if not isinstance(cfg.edge_ca_file, str) or not cfg.edge_enabled:
                raise ProbeError("CA_INVALID")
            reject_remote_path(cfg.edge_ca_file)
            path = Path(cfg.edge_ca_file)
            if not path.is_absolute() or path.is_symlink() or not path.is_file():
                raise ProbeError("CA_INVALID")
            if path.stat().st_size > 1048576:
                raise ProbeError("CA_INVALID")
        return cfg


def load_config(path):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ProbeError("CONFIG_DUPLICATE_KEY")
            result[key] = value
        return result
    try:
        reject_remote_path(path)
        path = Path(path)
        if path.is_symlink():
            raise ProbeError("CONFIG_INVALID")
        flags = os.O_RDONLY | getattr(os, "O_NONBLOCK", 0) | getattr(os, "O_NOFOLLOW", 0)
        descriptor = os.open(path, flags)
        with os.fdopen(descriptor, "rb") as stream:
            if not stat.S_ISREG(os.fstat(stream.fileno()).st_mode):
                raise ProbeError("CONFIG_INVALID")
            raw = stream.read(16385)
        if len(raw) > 16384:
            raise ProbeError("CONFIG_TOO_LARGE")
        return Config.parse(json.loads(raw.decode("utf-8"), object_pairs_hook=unique))
    except (OSError, UnicodeError, ValueError, RecursionError):
        raise ProbeError("CONFIG_INVALID") from None


class Budget:
    def __init__(self, seconds, clock=time.monotonic):
        self.clock = clock
        self.end = clock() + seconds

    def remaining(self, timeout):
        remaining = min(timeout, self.end - self.clock())
        if remaining <= 0:
            raise ProbeError("DEADLINE_EXCEEDED")
        return remaining


def run_bounded(argv, timeout):
    """Bound stdout and lifetime; kill only this child/process group."""
    try:
        proc = subprocess.Popen(argv, shell=False, stdin=subprocess.DEVNULL,
                                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                start_new_session=os.name == "posix",
                                env={key: value for key, value in os.environ.items()
                                     if key not in DOCKER_SELECTORS})
    except OSError:
        raise ProbeError("COMMAND_UNAVAILABLE") from None
    data = bytearray()
    overflow = threading.Event()

    def read():
        try:
            while True:
                chunk = proc.stdout.read(4096)
                if not chunk:
                    break
                if len(data) + len(chunk) > OUTPUT_LIMIT:
                    overflow.set()
                    break
                data.extend(chunk)
        except OSError:
            overflow.set()

    thread = threading.Thread(target=read, daemon=True)
    thread.start()
    end = time.monotonic() + timeout
    failure = None
    try:
        while proc.poll() is None or thread.is_alive():
            if overflow.is_set():
                failure = "OUTPUT_TOO_LARGE"
                break
            if time.monotonic() >= end:
                failure = "COMMAND_TIMEOUT"
                break
            thread.join(0.01)
        if overflow.is_set():
            failure = "OUTPUT_TOO_LARGE"
    except BaseException:
        failure = "COMMAND_INTERRUPTED"
        raise
    finally:
        if failure:
            try:
                if os.name == "posix":
                    os.killpg(proc.pid, signal.SIGKILL)
                elif proc.poll() is None:
                    proc.kill()
            except ProcessLookupError:
                pass
        try:
            proc.wait(timeout=1)
        except subprocess.TimeoutExpired:
            failure = "PROCESS_CLEANUP_UNCERTAIN"
        thread.join(1)
        if thread.is_alive():
            failure = "PROCESS_CLEANUP_UNCERTAIN"
        else:
            proc.stdout.close()
    if failure:
        raise ProbeError(failure)
    return proc.returncode, bytes(data)


class _MemorySocket:
    def __init__(self, raw):
        self.raw = raw

    def makefile(self, *args):
        return io.BytesIO(self.raw)


def decode_http(raw):
    """Parse only an already size-bounded HTTP response, including chunking."""
    try:
        if len(raw) > BODY_LIMIT + 16384:
            raise ProbeError("RESPONSE_TOO_LARGE")
        header, separator, _ = raw.partition(b"\r\n\r\n")
        if not separator or len(header) > 16384:
            raise ProbeError("HTTP_INVALID")
        response = http.client.HTTPResponse(_MemorySocket(raw))
        response.begin()
        # Preserve parsed status for the shared response contract; never follow Location.
        if response.getheader("Content-Encoding", "identity") != "identity":
            raise ProbeError("HTTP_ENCODING_UNSUPPORTED")
        expected = response.length
        if expected is not None and expected > BODY_LIMIT:
            raise ProbeError("RESPONSE_TOO_LARGE")
        body = response.read(BODY_LIMIT + 1)
        if expected is not None and len(body) != expected:
            raise ProbeError("HTTP_INVALID")
        if len(body) > BODY_LIMIT:
            raise ProbeError("RESPONSE_TOO_LARGE")
        return response.status, response.getheader("Content-Type", ""), body
    except (http.client.HTTPException, ValueError, OSError):
        raise ProbeError("HTTP_INVALID") from None


def local_http(port, path, timeout, server_name=None, ca_file=None):
    """No URL, proxy, redirect, credentials, DNS target or remote-IP input."""
    end = time.monotonic() + timeout
    def remaining():
        left = end - time.monotonic()
        if left <= 0:
            raise ProbeError("HTTP_TIMEOUT")
        return left
    conn = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    try:
        conn.settimeout(remaining())
        conn.connect(("127.0.0.1", port))
        if server_name:
            context = ssl.create_default_context(cafile=ca_file)
            conn.settimeout(remaining())
            conn = context.wrap_socket(conn, server_hostname=server_name)
        host = server_name or "127.0.0.1"
        host += "" if server_name and port == 443 else ":" + str(port)
        request = ("GET " + path + " HTTP/1.0\r\nHost: " + host
                   + "\r\nConnection: close\r\nAccept: */*\r\n\r\n")
        conn.settimeout(remaining())
        conn.sendall(request.encode("ascii"))
        data = bytearray()
        while True:
            remaining = end - time.monotonic()
            if remaining <= 0:
                raise ProbeError("HTTP_TIMEOUT")
            conn.settimeout(remaining)
            chunk = conn.recv(min(4096, BODY_LIMIT + 16385 - len(data)))
            if not chunk:
                break
            data.extend(chunk)
            if len(data) > BODY_LIMIT + 16384:
                raise ProbeError("RESPONSE_TOO_LARGE")
            if b"\r\n\r\n" not in data and len(data) > 16384:
                raise ProbeError("RESPONSE_TOO_LARGE")
        return decode_http(bytes(data))
    except ssl.SSLError:
        raise ProbeError("TLS_FAILED") from None
    except (TimeoutError, socket.timeout):
        raise ProbeError("HTTP_TIMEOUT") from None
    except OSError:
        raise ProbeError("HTTP_CONNECTION_FAILED") from None
    finally:
        conn.close()


INSPECT = ('{"id":{{json .Id}},"project":{{json (index .Config.Labels '
           '"com.docker.compose.project")}},"service":{{json (index .Config.Labels '
           '"com.docker.compose.service")}},"status":{{json .State.Status}},'
           '"running":{{json .State.Running}},"restarting":{{json .State.Restarting}},'
           '"oom_killed":{{json .State.OOMKilled}},"exit_code":{{json .State.ExitCode}},'
           '"restart_count":{{json .RestartCount}},"started_at":{{json .State.StartedAt}},'
           '"health":{{if .State.Health}}{{json .State.Health.Status}}{{else}}null{{end}},'
           '"ports":{{json .NetworkSettings.Ports}}}')
READINESS = ('exec pg_isready -t 2 -h 127.0.0.1 -p 5432 '
             '-U "$POSTGRES_USER" -d "$POSTGRES_DB"')
SQL = ('export PGPASSWORD="$POSTGRES_PASSWORD" PGCONNECT_TIMEOUT=2; '
       'export PGOPTIONS="-c default_transaction_read_only=on -c statement_timeout=2000"; '
       'exec psql -X -v ON_ERROR_STOP=1 -qAt -h 127.0.0.1 -p 5432 '
       '-U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT 1"')
NLP = ('import http.client,json,signal; signal.alarm(4); '
       'c=http.client.HTTPConnection("127.0.0.1",8000,timeout=2); '
       'c.request("GET","/health",headers={"Connection":"close"}); r=c.getresponse(); '
       'b=r.read(65537); '
       'print(json.dumps({"status":r.status,"type":r.getheader("Content-Type",""),'
       '"body":b.decode("utf-8")}))')


@dataclasses.dataclass(frozen=True)
class HttpObservation:
    response: tuple
    # A matching port and stable Docker snapshots do not authenticate a responder.
    origin_verified: bool = False
    # Correlation under a trusted local host/daemon, never responder authentication.
    binding_verified: bool = False
    tls_verified: bool = False


def _probe_window(method):
    def bounded(self, *args, **kwargs):
        parent = self.budget
        self.budget = Budget(parent.remaining(self.cfg.timeout_seconds), parent.clock)
        try:
            return method(self, *args, **kwargs)
        finally:
            self.budget = parent
    return bounded


class LocalAdapter:
    def __init__(self, cfg, budget, runner=run_bounded, http=local_http):
        self.cfg, self.budget, self.runner, self.http = cfg, budget, runner, http
        self.endpoint = None

    def command(self, args):
        if any(os.environ.get(key) for key in DOCKER_SELECTORS):
            raise ProbeError("REMOTE_DOCKER_SELECTOR")
        prefix = ["docker"] if self.endpoint is None else ["docker", "--host", self.endpoint]
        return self.runner([*prefix, *args],
                           self.budget.remaining(self.cfg.timeout_seconds))

    def prepare(self):
        if any(os.environ.get(key) for key in
               DOCKER_SELECTORS):
            raise ProbeError("REMOTE_DOCKER_SELECTOR")
        code, raw = self.command(["context", "inspect", "--format",
                                  "{{.Endpoints.docker.Host}}"])
        endpoint = raw.decode("ascii", errors="replace").strip()
        local = (endpoint.startswith("unix:///") and endpoint.endswith("/docker.sock")
                 or endpoint in ("npipe:////./pipe/docker_engine",
                                 "npipe:////./pipe/dockerDesktopLinuxEngine"))
        if code or not local:
            raise ProbeError("LOCAL_DOCKER_UNVERIFIED")
        self.endpoint = endpoint

    def container(self, service):
        project = self.cfg.edge_project if service == "edge" else self.cfg.project
        code, raw = self.command(["ps", "--all", "--no-trunc", "--filter",
                                  "label=com.docker.compose.project=" + project,
                                  "--filter", "label=com.docker.compose.service=" + service,
                                  "--format", "{{.ID}}"])
        if code:
            raise ProbeError("DOCKER_FAILED")
        ids = raw.decode("ascii", errors="replace").split()
        if not ids:
            raise ProbeError("CONTAINER_MISSING")
        if len(ids) != 1 or not ID.fullmatch(ids[0]):
            raise ProbeError("CONTAINER_AMBIGUOUS")
        code, raw = self.command(["inspect", "--format", INSPECT, ids[0]])
        try:
            state = json.loads(raw)
        except (ValueError, UnicodeError):
            raise ProbeError("DOCKER_INVALID") from None
        if code or not isinstance(state, dict):
            raise ProbeError("DOCKER_INVALID")
        expected = {"id", "project", "service", "status", "running", "restarting",
                    "oom_killed", "exit_code", "restart_count", "started_at", "health", "ports"}
        if (set(state) != expected or state["id"] != ids[0]
                or state["project"] != project or state["service"] != service
                or state["status"] not in ("created", "running", "paused", "restarting",
                                           "removing", "exited", "dead")
                or any(type(state[k]) is not bool for k in ("running", "restarting", "oom_killed"))
                or any(type(state[k]) is not int for k in ("exit_code", "restart_count"))
                or state["health"] not in (None, "healthy", "starting", "unhealthy")
                or not isinstance(state["ports"], (dict, type(None)))
                or not isinstance(state["started_at"], str)):
            raise ProbeError("DOCKER_INVALID")
        return state

    def assert_stable(self, state):
        current = self.container(state["service"])
        if current != state:
            raise ProbeError("INSTANCE_CHANGED")

    @_probe_window
    def probe_db(self, state, sql=False):
        self.assert_stable(state)
        try:
            code, raw = self.command(["exec", state["id"], "sh", "-c", SQL if sql else READINESS])
        finally:
            self.assert_stable(state)
        return code == 0 and (not sql or raw.strip() == b"1")

    @_probe_window
    def probe_nlp(self, state):
        self.assert_stable(state)
        try:
            code, raw = self.command(["exec", state["id"], "python", "-c", NLP])
        finally:
            self.assert_stable(state)
        try:
            item = json.loads(raw)
            if code or set(item) != {"status", "type", "body"}:
                raise ValueError
            body = item["body"].encode("utf-8")
            if len(body) > BODY_LIMIT:
                raise ProbeError("RESPONSE_TOO_LARGE")
            return item["status"], item["type"], body
        except (ValueError, TypeError, KeyError, AttributeError):
            raise ProbeError("NLP_RESPONSE_INVALID") from None

    @_probe_window
    def request(self, state, port, path, edge=False):
        if port is None:
            raise ProbeError("PORT_NOT_CONFIGURED")
        bindings = (state.get("ports") or {}).get("8443/tcp" if edge else "8080/tcp") or []
        if not any(isinstance(b, dict) and b.get("HostIp") == "127.0.0.1"
                   and b.get("HostPort") == str(port) for b in bindings):
            raise ProbeError("TARGET_BINDING_MISMATCH")
        self.assert_stable(state)
        try:
            response = self.http(port, path, self.budget.remaining(self.cfg.timeout_seconds),
                                 self.cfg.edge_server_name if edge else None,
                                 self.cfg.edge_ca_file if edge else None)
        finally:
            self.assert_stable(state)
        correlated = (self.endpoint is not None and state["running"]
                      and state["status"] == "running" and not state["restarting"]
                      and not state["oom_killed"] and state["health"] in (None, "healthy"))
        return HttpObservation(response, binding_verified=correlated, tls_verified=edge)


def result(status, reason, **fields):
    return {"status": status, "reason": reason, **fields}


def aggregate(services):
    if any(s.get("required") and s.get("status") == "unhealthy" for s in services.values()):
        return "unhealthy"
    if any(name not in services or not services[name].get("required")
           for name in ("db", "api", "web")):
        return "unknown"
    if any(s["required"] and not s["enabled"] for s in services.values()):
        return "unknown"
    active = [s for s in services.values() if s["enabled"]]
    required = [s["status"] for s in active if s["required"]]
    if not required or any(x not in STATUSES or x == "disabled" for x in required):
        return "unknown"
    if "unhealthy" in required:
        return "unhealthy"
    if any(s in ("unknown", "not_checked") for s in required):
        return "unknown"
    if any(s["status"] != "healthy" for s in active):
        return "degraded"
    return "healthy"


def combine(checks):
    states = [c["status"] for c in checks.values() if c.get("required", True)]
    if "unhealthy" in states:
        return "unhealthy"
    if not states or any(x not in STATUSES or x == "disabled" for x in states):
        return "unknown"
    if any(x in ("unknown", "not_checked") for x in states):
        return "unknown"
    return "degraded" if "degraded" in states else "healthy"


class _IndexParser(HTMLParser):
    def __init__(self, base):
        super().__init__(convert_charrefs=True)
        self.base, self.html, self.asset, self.invalid = base, False, False, False

    def handle_starttag(self, tag, attrs):
        if len(dict(attrs)) != len(attrs):
            self.invalid = True
        attrs = dict(attrs)
        self.html |= tag == "html"
        if tag == "base":
            self.invalid = True
        key = "src" if tag == "script" else "href" if tag == "link" else None
        ref = attrs.get(key) if key else None
        if ref is None:
            return
        if ref.startswith("//") or ":" in ref or "\\" in ref or "%" in ref:
            self.invalid = True
            return
        path = ref.split("?", 1)[0].split("#", 1)[0]
        if any(part in (".", "..") for part in path.split("/")):
            self.invalid = True
        elif path.startswith(self.base + "assets/") and len(path) > len(self.base + "assets/"):
            self.asset = True


def check_response(response, contract, base="/", expected_fingerprint=None):
    observation = response if isinstance(response, HttpObservation) else None
    if observation:
        response = observation.response
    code, kind, body = response
    if type(code) is not int or not isinstance(body, bytes) or not isinstance(kind, str):
        raise ProbeError("HTTP_INVALID")
    if len(body) > BODY_LIMIT:
        raise ProbeError("RESPONSE_TOO_LARGE")
    if 300 <= code < 400:
        return result("unhealthy", "REDIRECT_REFUSED", http_status=code)
    valid = False
    fingerprint_match = "unverified"
    if contract in ("api", "nlp") and kind.split(";")[0].strip().lower() == "application/json":
        try:
            value = json.loads(body)
            if isinstance(value, dict):
                valid = (code == 401 and value.get("code") == "UNAUTHENTICATED"
                         if contract == "api" else
                         code == 200 and value.get("status") == "ok"
                         and isinstance(value.get("config_fingerprint"), str)
                         and bool(value["config_fingerprint"].strip()))
                if contract == "nlp" and valid and expected_fingerprint is not None:
                    fingerprint_match = ("matched" if value["config_fingerprint"] == expected_fingerprint
                                         else "mismatch")
                    valid = fingerprint_match == "matched"
        except (ValueError, UnicodeError):
            pass
    elif contract == "web_health":
        valid = (code == 200 and kind.split(";")[0].strip().lower() == "text/plain"
                 and body.strip() == b"ok")
    elif contract == "index":
        try:
            parser = _IndexParser(base)
            parser.feed(body.decode("utf-8"))
            valid = (code == 200 and kind.split(";")[0].strip().lower() == "text/html"
                     and parser.html and parser.asset and not parser.invalid)
        except (ValueError, UnicodeError):
            valid = False
    evidence = {
        "contract_status": "healthy" if valid else "unhealthy",
        "origin_verified": bool(observation and observation.origin_verified),
        "origin_level": ("authenticated_by_adapter" if observation and observation.origin_verified
                         else "unverified"),
        "container_response_association": (
            "stable_local_binding" if observation and observation.binding_verified
            else "unverified" if observation else "adapter_contract_only"),
        "tls_peer_verified": bool(observation and observation.tls_verified),
        "fingerprint_match": fingerprint_match,
        "business_functions_verified": False,
        "f19_restart_verified": False,
    }
    if observation and not (observation.origin_verified or observation.binding_verified):
        return result("unknown", "HTTP_ORIGIN_UNVERIFIED", http_status=code, **evidence)
    return result("healthy" if valid else "unhealthy",
                  "OPERATIONAL_CONTRACT_MET" if valid and observation and not observation.origin_verified
                  else "CONTRACT_MET" if valid else "HTTP_CONTRACT_FAILED",
                  http_status=code, **evidence)


def inspect_health(state, service, cfg, now):
    if state["oom_killed"]:
        return result("unhealthy", "OOM_KILLED")
    if state["restarting"] or state["status"] == "restarting":
        return result("unhealthy", "RESTARTING")
    if not state["running"] or state["status"] != "running":
        return result("unhealthy", "NOT_RUNNING")
    if state["health"] == "healthy":
        return result("healthy", "DOCKER_HEALTHY")
    if state["health"] == "unhealthy":
        return result("unhealthy", "DOCKER_UNHEALTHY")
    if state["health"] == "starting":
        if service == "nlp":
            try:
                started = dt.datetime.fromisoformat(state["started_at"].replace("Z", "+00:00"))
                age = (now - started).total_seconds()
                if age < 0:
                    raise ValueError
                if age > cfg.nlp_startup_grace_seconds:
                    return result("unhealthy", "NLP_STARTUP_GRACE_EXCEEDED")
            except (ValueError, TypeError):
                return result("unknown", "START_TIME_INVALID")
        return result("unknown", "STARTING")
    return result("not_checked", "HEALTHCHECK_ABSENT", required=service != "edge")


def collect(cfg, adapter=None, execute=False, clock=time.monotonic, utc=None):
    utc = utc or (lambda: dt.datetime.now(dt.timezone.utc))
    begin, start = utc(), clock()
    budget = Budget(cfg.deadline_seconds, clock)
    adapter = adapter or LocalAdapter(cfg, budget)
    enabled = {"db": True, "api": True, "web": True,
               "nlp": cfg.nlp_enabled, "edge": cfg.edge_enabled}
    required = {"db": True, "api": True, "web": True,
                "nlp": cfg.nlp_required, "edge": cfg.edge_required}
    services, states = {}, {}
    for name in SERVICES:
        services[name] = {"enabled": enabled[name], "required": required[name],
                          "status": "not_checked" if enabled[name] else "disabled",
                          "container": None, "checks": {}}
    connections = {
        "api_db": result("unknown", "NO_READ_ONLY_APPLICATION_CONTRACT"),
        "api_nlp": result("unknown" if cfg.nlp_enabled else "disabled",
                          "NO_READ_ONLY_APPLICATION_CONTRACT" if cfg.nlp_enabled else "EXPLICITLY_DISABLED"),
        "api_documents": result("not_checked", "NO_NONMUTATING_STORAGE_CONTRACT"),
        "web_api": result("not_checked", "PROBE_NOT_RUN"),
        "edge_web": result("not_checked" if cfg.edge_enabled else "disabled", "PROBE_NOT_RUN"),
    }

    def attempt(call):
        before = clock()
        try:
            budget.remaining(cfg.timeout_seconds)
            value = call()
            budget.remaining(cfg.timeout_seconds)
        except ProbeError as error:
            reason = str(error)
            # Adapter exceptions cannot inject raw data into the public report.
            if reason not in REASONS:
                reason = "PROBE_FAILED"
            failure = "unhealthy" if reason == "CONTAINER_MISSING" else "unknown"
            value = result(failure, reason)
        except Exception:
            value = result("unknown", "PROBE_FAILED")
        value["elapsed_ms"] = max(0, round((clock() - before) * 1000))
        return value

    ready = result("not_checked", "EXECUTION_NOT_APPROVED")
    if execute:
        ready = attempt(lambda: (adapter.prepare(), result("healthy", "LOCAL_TARGET_VERIFIED"))[1])
    for name, service in services.items():
        if not service["enabled"]:
            continue
        if ready["status"] != "healthy":
            service["checks"]["target"] = dict(ready)
            service["status"] = combine(service["checks"])
            continue

        def state_check():
            state = adapter.container(name)
            states[name] = state
            service["container"] = {key: state[key] for key in
                                    ("id", "status", "health", "exit_code",
                                     "restart_count", "oom_killed", "started_at")}
            return inspect_health(state, name, cfg, utc())
        service["checks"]["container"] = attempt(state_check)

    def add(name, key, call):
        service = services[name]
        if name not in states or not states[name]["running"]:
            service["checks"][key] = result("not_checked", "CONTAINER_NOT_READY")
        elif service["checks"]["container"]["status"] not in ("healthy", "not_checked"):
            service["checks"][key] = result("not_checked", "CONTAINER_NOT_READY")
        else:
            service["checks"][key] = attempt(call)

    if ready["status"] == "healthy":
        add("db", "readiness", lambda: result(
            "healthy" if adapter.probe_db(states["db"]) else "unhealthy",
            "PG_READINESS_RESULT"))
        if cfg.db_sql:
            add("db", "sql", lambda: result(
                "healthy" if adapter.probe_db(states["db"], sql=True) else "unhealthy",
                "SQL_SELECT_RESULT"))
        else:
            services["db"]["checks"]["sql"] = result("not_checked", "SQL_NOT_APPROVED")
        add("api", "endpoint", lambda: check_response(
            adapter.request(states["api"], cfg.api_port, "/api/auth/me"), "api"))
        route = "edge" if cfg.access_mode == "edge" else "web"

        def web_request(path, contract):
            if route not in states or not states[route]["running"]:
                raise ProbeError("ROUTE_CONTAINER_NOT_READY")
            return check_response(adapter.request(
                states[route], cfg.edge_port if route == "edge" else cfg.web_port,
                path, edge=route == "edge"), contract, cfg.base_path)
        health_path = cfg.base_path + "healthz" if route == "edge" else "/healthz"
        add("web", "endpoint", lambda: web_request(health_path, "web_health"))
        add("web", "static", lambda: web_request(cfg.base_path, "index"))
        proxy_path = cfg.base_path + "api/auth/me" if route == "edge" else "/api/auth/me"
        connections["web_api"] = attempt(lambda: web_request(proxy_path, "api"))
        if cfg.nlp_enabled:
            add("nlp", "endpoint", lambda: check_response(
                adapter.probe_nlp(states["nlp"]), "nlp",
                expected_fingerprint=cfg.nlp_expected_fingerprint))
        if cfg.edge_enabled:
            add("edge", "endpoint", lambda: check_response(adapter.request(
                states["edge"], cfg.edge_port, cfg.base_path, edge=True), "index", cfg.base_path))
            connections["edge_web"] = dict(services["edge"]["checks"]["endpoint"])
        for service in services.values():
            if service["enabled"]:
                service["status"] = combine(service["checks"])
    overall = aggregate(services)
    if overall == "healthy" and connections["web_api"]["status"] != "healthy":
        overall = "degraded"
    return {
        "schema_version": SCHEMA_VERSION, "reason": None, "started_at": begin.isoformat(),
        "finished_at": utc().isoformat(), "duration_ms": max(0, round((clock() - start) * 1000)),
        "project": cfg.project, "access_mode": cfg.access_mode, "base_path": cfg.base_path,
        "status": overall, "exit_code": EXIT_CODES[overall], "services": services,
        "connections": connections,
        "unverified": ["BUSINESS_FUNCTIONS", "API_DB_LINK", "API_NLP_LINK",
                       "DOCUMENT_STORAGE_ACCESS", "HTTP_DRAIN", "BACKGROUND_DRAIN",
                       "OTHER_WRITERS", "DB_PDF_CONSISTENCY", "AUTHENTICATED_USER_FLOW",
                       "HOST_HTTP_ORIGIN", "PROXY_UPSTREAM_IDENTITY", "APPROVED_MODEL_MATCH"],
        "assessment": assessment_scope(),
        "license_review_complete": False,
    }


REASONS = {
    "DEADLINE_EXCEEDED", "COMMAND_UNAVAILABLE", "COMMAND_TIMEOUT", "OUTPUT_TOO_LARGE",
    "PROCESS_CLEANUP_UNCERTAIN", "RESPONSE_TOO_LARGE", "HTTP_INVALID", "REDIRECT_REFUSED",
    "HTTP_ENCODING_UNSUPPORTED", "TLS_FAILED", "HTTP_TIMEOUT", "HTTP_CONNECTION_FAILED",
    "REMOTE_DOCKER_SELECTOR", "LOCAL_DOCKER_UNVERIFIED", "DOCKER_FAILED", "DOCKER_INVALID",
    "CONTAINER_MISSING", "CONTAINER_AMBIGUOUS", "NLP_RESPONSE_INVALID", "PORT_NOT_CONFIGURED",
    "TARGET_BINDING_MISMATCH", "ROUTE_CONTAINER_NOT_READY", "INSTANCE_CHANGED",
}


def assessment_scope():
    return {
        "scope": "availability_contracts_only",
        "trust_assumption": "trusted_local_host_and_docker_daemon",
        "strong_http_origin_verified": False,
        "business_functions_verified": False,
        "f19_restart_verified": False,
        "shutdown_verified": False,
        "db_pdf_consistency_verified": False,
        "snapshot_atomic": False,
    }


def summary(report):
    lines = [report["status"] + " (exit " + str(report["exit_code"]) + ")"]
    for name, item in report["services"].items():
        lines.append(name + ": " + item["status"] + (" [required]" if item["required"] else " [optional]"))
        lines.extend("  " + key + ": " + value["status"] + " / " + value["reason"]
                     for key, value in item["checks"].items())
    lines.extend(key + ": " + value["status"] + " / " + value["reason"]
                 for key, value in report["connections"].items())
    lines.append("Scope: availability contracts only; strong HTTP origin, F19 restart, drain/consistency unverified.")
    for name, item in report["services"].items():
        for key, check in item["checks"].items():
            if "origin_verified" in check:
                lines.append(name + "/" + key + ": origin=" + check["origin_level"] +
                             "; association=" + check["container_response_association"])
    return "\n".join(lines)


class SafeParser(argparse.ArgumentParser):
    def error(self, message):
        raise ProbeError("ARGUMENT_INVALID")


def error_report(reason):
    now = dt.datetime.now(dt.timezone.utc).isoformat()
    return {"schema_version": SCHEMA_VERSION, "reason": reason,
            "started_at": now, "finished_at": now, "duration_ms": 0,
            "project": None, "access_mode": None, "base_path": None,
            "status": "unknown", "exit_code": 2, "services": {}, "connections": {},
            "unverified": ["EXECUTION_NOT_COMPLETED"], "assessment": assessment_scope(),
            "license_review_complete": False}


def main(argv=None):
    parser = SafeParser(description=__doc__)
    parser.add_argument("--config", required=True)
    parser.add_argument("--format", choices=("json", "text"), default="json")
    parser.add_argument("--execute-local", action="store_true",
                        help="Explicit approval to probe the configured local deployment")
    try:
        args = parser.parse_args(argv)
        cfg = load_config(args.config)
        report = collect(cfg, execute=args.execute_local)
        print(json.dumps(report, ensure_ascii=False) if args.format == "json" else summary(report))
        return report["exit_code"]
    except KeyboardInterrupt:
        print(json.dumps(error_report("INTERRUPTED")))
        return 2
    except ProbeError:
        print(json.dumps(error_report("CONFIG_INVALID")))
        return 2
    except Exception:
        print(json.dumps(error_report("INTERNAL_ERROR")))
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

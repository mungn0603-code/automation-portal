"""Synthetic probes only: never access Docker, SQL, HTTP or model services."""
import contextlib
import copy
import datetime as dt
import importlib.util
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("service_health", ROOT / "ops/service_health.py")
import sys
health = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = health
SPEC.loader.exec_module(health)
NOW = dt.datetime(2026, 11, 24, 12, 0, tzinfo=dt.timezone.utc)


def config(**updates):
    value = {"project": "demo", "api_port": 18080, "web_port": 18081}
    value.update(updates)
    return health.Config.parse(value)


def state(name="api", **updates):
    value = {"id": "a" * 64, "project": "demo", "service": name,
             "status": "running", "running": True, "restarting": False,
             "oom_killed": False, "exit_code": 0, "restart_count": 0,
             "started_at": "2026-11-24T11:59:00Z", "health": "healthy",
             "ports": {"8080/tcp": [{"HostIp": "127.0.0.1", "HostPort": "18080"}]}}
    value.update(updates)
    return value


API = (401, "application/json;charset=UTF-8", b'{"code":"UNAUTHENTICATED"}')
NLP = (200, "application/json", b'{"status":"ok","config_fingerprint":"synthetic"}')


class FakeAdapter:
    def __init__(self, cfg):
        self.cfg = cfg
        self.states = {name: state(name) for name in health.SERVICES}
        self.responses = {}
        self.calls = []
        self.db_ready = True
        self.sql = True
        self.nlp = NLP

    def prepare(self):
        self.calls.append("prepare")

    def container(self, name):
        self.calls.append("container:" + name)
        value = self.states[name]
        if isinstance(value, Exception):
            raise value
        return copy.deepcopy(value)

    def probe_db(self, value, sql=False):
        self.calls.append("sql" if sql else "readiness")
        return self.sql if sql else self.db_ready

    def probe_nlp(self, value):
        self.calls.append("nlp")
        return self.nlp

    def request(self, value, port, path, edge=False):
        self.calls.append(("http", value["service"], path, edge))
        response = self.responses.get((value["service"], path))
        if isinstance(response, Exception):
            raise response
        if response is not None:
            return response
        if path.endswith("api/auth/me"):
            return API
        if path.endswith("healthz"):
            return 200, "text/plain", b"ok\n"
        return 200, "text/html", (f'<html><script src="{self.cfg.base_path}assets/app.js"></script></html>').encode()


class HealthTests(unittest.TestCase):
    def run_report(self, cfg=None, fake=None, execute=True, **kwargs):
        cfg = cfg or config()
        fake = fake or FakeAdapter(cfg)
        # Guard against accidental integration in these tests.
        with patch.object(health.subprocess, "Popen", side_effect=AssertionError("process forbidden")), \
             patch.object(health.socket, "socket", side_effect=AssertionError("network forbidden")):
            return health.collect(cfg, fake, execute=execute, utc=lambda: NOW, **kwargs)

    def test_all_required_healthy(self):
        report = self.run_report()
        self.assertEqual(("healthy", 0), (report["status"], report["exit_code"]))
        self.assertEqual("unknown", report["connections"]["api_db"]["status"])
        self.assertEqual("disabled", report["services"]["nlp"]["status"])

    def test_default_execution_gate(self):
        fake = FakeAdapter(config())
        report = self.run_report(fake=fake, execute=False)
        self.assertEqual([], fake.calls)
        self.assertEqual(("unknown", 2), (report["status"], report["exit_code"]))

    def test_required_stopped(self):
        fake = FakeAdapter(config())
        fake.states["api"].update(running=False, status="exited")
        self.assertEqual("unhealthy", self.run_report(fake=fake)["status"])

    def test_optional_disabled_not_discovered(self):
        fake = FakeAdapter(config())
        report = self.run_report(fake=fake)
        self.assertNotIn("container:nlp", fake.calls)
        self.assertNotIn("container:edge", fake.calls)
        self.assertEqual("disabled", report["services"]["edge"]["status"])

    def test_enabled_optional_missing(self):
        cfg = config(nlp_enabled=True, nlp_startup_grace_seconds=180)
        fake = FakeAdapter(cfg)
        fake.states["nlp"] = health.ProbeError("CONTAINER_MISSING")
        report = self.run_report(cfg, fake)
        self.assertEqual("degraded", report["status"])
        self.assertEqual("unhealthy", report["services"]["nlp"]["status"])

    def test_required_nlp_missing(self):
        cfg = config(nlp_enabled=True, nlp_required=True, nlp_startup_grace_seconds=180)
        fake = FakeAdapter(cfg)
        fake.states["nlp"] = health.ProbeError("CONTAINER_MISSING")
        self.assertEqual("unhealthy", self.run_report(cfg, fake)["status"])

    def test_running_unhealthy(self):
        fake = FakeAdapter(config())
        fake.states["api"]["health"] = "unhealthy"
        report = self.run_report(fake=fake)
        self.assertEqual("unhealthy", report["services"]["api"]["status"])
        self.assertNotIn(("http", "api", "/api/auth/me", False), fake.calls)

    def test_starting_is_unknown(self):
        fake = FakeAdapter(config())
        fake.states["api"]["health"] = "starting"
        self.assertEqual("unknown", self.run_report(fake=fake)["status"])

    def test_restarting(self):
        fake = FakeAdapter(config())
        fake.states["db"]["restarting"] = True
        self.assertEqual("RESTARTING", self.run_report(fake=fake)["services"]["db"]["checks"]["container"]["reason"])

    def test_healthcheck_absent_not_healthy(self):
        fake = FakeAdapter(config())
        fake.states["api"]["health"] = None
        report = self.run_report(fake=fake)
        self.assertEqual("not_checked", report["services"]["api"]["checks"]["container"]["status"])
        self.assertEqual("unknown", report["status"])

    def test_oom_killed(self):
        fake = FakeAdapter(config())
        fake.states["api"]["oom_killed"] = True
        self.assertEqual("unhealthy", self.run_report(fake=fake)["status"])

    def test_docker_failure(self):
        fake = FakeAdapter(config())
        fake.prepare = lambda: (_ for _ in ()).throw(health.ProbeError("DOCKER_FAILED"))
        self.assertEqual("unknown", self.run_report(fake=fake)["status"])

    def test_pg_readiness_failure(self):
        fake = FakeAdapter(config())
        fake.db_ready = False
        self.assertEqual("unhealthy", self.run_report(fake=fake)["services"]["db"]["status"])

    def test_ready_not_sql_authenticated(self):
        fake = FakeAdapter(config())
        fake.sql = False
        report = self.run_report(fake=fake)
        checks = report["services"]["db"]["checks"]
        self.assertEqual("healthy", checks["readiness"]["status"])
        self.assertEqual("unhealthy", checks["sql"]["status"])

    def test_sql_disabled_blocks_overall_healthy(self):
        report = self.run_report(config(db_sql=False))
        self.assertEqual("unknown", report["status"])
        self.assertEqual("not_checked", report["services"]["db"]["checks"]["sql"]["status"])

    def test_api_expected_401(self):
        self.assertEqual("healthy", health.check_response(API, "api")["status"])

    def test_api_wrong_401(self):
        self.assertEqual("unhealthy", health.check_response(
            (401, "application/json", b'{"code":"INVALID_SERVICE_TOKEN"}'), "api")["status"])

    def test_api_wrong_content_type(self):
        self.assertEqual("unhealthy", health.check_response(
            (401, "text/html", b'{"code":"UNAUTHENTICATED"}'), "api")["status"])

    def test_api_500(self):
        self.assertEqual("unhealthy", health.check_response(
            (500, "application/json", b'{"code":"UNAUTHENTICATED"}'), "api")["status"])

    def test_api_200_not_unauth_health(self):
        self.assertEqual("unhealthy", health.check_response((200, "application/json", b'{}'), "api")["status"])

    def test_http_timeout(self):
        fake = FakeAdapter(config())
        fake.responses["api", "/api/auth/me"] = health.ProbeError("HTTP_TIMEOUT")
        report = self.run_report(fake=fake)
        self.assertEqual("unknown", report["status"])
        self.assertEqual("HTTP_TIMEOUT", report["services"]["api"]["checks"]["endpoint"]["reason"])

    def test_connection_refused(self):
        fake = FakeAdapter(config())
        fake.responses["api", "/api/auth/me"] = health.ProbeError("HTTP_CONNECTION_FAILED")
        self.assertEqual("unknown", self.run_report(fake=fake)["status"])

    def test_response_body_limit(self):
        with self.assertRaisesRegex(health.ProbeError, "RESPONSE_TOO_LARGE"):
            health.check_response((200, "text/html", b"x" * 65537), "index")

    def test_web_ok_proxy_failed(self):
        fake = FakeAdapter(config())
        fake.responses["web", "/api/auth/me"] = (502, "text/html", b"bad")
        report = self.run_report(fake=fake)
        self.assertEqual("healthy", report["services"]["web"]["status"])
        self.assertEqual("unhealthy", report["connections"]["web_api"]["status"])
        self.assertEqual("degraded", report["status"])

    def test_portal_direct_paths(self):
        cfg = config(base_path="/portal/")
        fake = FakeAdapter(cfg)
        self.assertEqual("healthy", self.run_report(cfg, fake)["status"])
        for path in ("/healthz", "/portal/", "/api/auth/me"):
            self.assertIn(("http", "web", path, False), fake.calls)

    def test_wrong_asset_prefix(self):
        self.assertEqual("unhealthy", health.check_response(
            (200, "text/html", b'<html><script src="/assets/a.js"></script></html>'),
            "index", "/portal/")["status"])

    def test_spa_html_is_not_healthz(self):
        self.assertEqual("unhealthy", health.check_response(
            (200, "text/html", b"<html>ok</html>"), "web_health")["status"])

    def test_nlp_startup_grace(self):
        cfg = config(nlp_enabled=True, nlp_startup_grace_seconds=180)
        fake = FakeAdapter(cfg)
        fake.states["nlp"]["health"] = "starting"
        report = self.run_report(cfg, fake)
        self.assertEqual("STARTING", report["services"]["nlp"]["checks"]["container"]["reason"])
        self.assertNotIn("nlp", fake.calls)

    def test_nlp_startup_expired(self):
        cfg = config(nlp_enabled=True, nlp_startup_grace_seconds=10)
        fake = FakeAdapter(cfg)
        fake.states["nlp"]["health"] = "starting"
        self.assertEqual("NLP_STARTUP_GRACE_EXCEEDED",
                         self.run_report(cfg, fake)["services"]["nlp"]["checks"]["container"]["reason"])

    def test_nlp_invalid_start_time(self):
        cfg = config(nlp_enabled=True, nlp_startup_grace_seconds=180)
        fake = FakeAdapter(cfg)
        fake.states["nlp"].update(health="starting", started_at="bad")
        self.assertEqual("unknown", self.run_report(cfg, fake)["services"]["nlp"]["status"])

    def test_nlp_missing_fingerprint(self):
        self.assertEqual("unhealthy", health.check_response(
            (200, "application/json", b'{"status":"ok"}'), "nlp")["status"])

    def test_nlp_invalid_schema(self):
        self.assertEqual("unhealthy", health.check_response(
            (200, "application/json", b'[]'), "nlp")["status"])

    def test_nlp_healthy_no_link_claim(self):
        cfg = config(nlp_enabled=True, nlp_startup_grace_seconds=180)
        report = self.run_report(cfg)
        self.assertEqual("healthy", report["services"]["nlp"]["status"])
        self.assertEqual("unknown", report["connections"]["api_nlp"]["status"])

    def test_edge_without_docker_health(self):
        cfg = config(edge_enabled=True, edge_project="demo-edge", edge_port=8443,
                     edge_server_name="demo.example", edge_required=True)
        fake = FakeAdapter(cfg)
        fake.states["edge"]["health"] = None
        report = self.run_report(cfg, fake)
        self.assertEqual("healthy", report["services"]["edge"]["status"])
        self.assertEqual("HEALTHCHECK_ABSENT", report["services"]["edge"]["checks"]["container"]["reason"])

    def test_edge_access_uses_prefixed_health_and_proxy(self):
        cfg = config(access_mode="edge", base_path="/portal/", edge_enabled=True,
                     edge_project="demo-edge", edge_port=8443, edge_server_name="demo.example")
        fake = FakeAdapter(cfg)
        self.assertEqual("healthy", self.run_report(cfg, fake)["status"])
        self.assertIn(("http", "edge", "/portal/healthz", True), fake.calls)
        self.assertIn(("http", "edge", "/portal/api/auth/me", True), fake.calls)
        self.assertNotIn(("http", "web", "/healthz", False), fake.calls)

    def test_edge_tls_failure_not_success(self):
        cfg = config(edge_enabled=True, edge_project="demo-edge", edge_port=8443,
                     edge_server_name="demo.example")
        fake = FakeAdapter(cfg)
        fake.responses["edge", "/"] = health.ProbeError("TLS_FAILED")
        self.assertEqual("degraded", self.run_report(cfg, fake)["status"])

    def test_unknown_required_precedes_optional_degraded(self):
        cfg = config(nlp_enabled=True, nlp_startup_grace_seconds=180)
        fake = FakeAdapter(cfg)
        fake.states["nlp"] = health.ProbeError("CONTAINER_MISSING")
        fake.states["api"] = health.ProbeError("DOCKER_FAILED")
        self.assertEqual("unknown", self.run_report(cfg, fake)["status"])

    def test_deadline(self):
        ticks = iter([0, 0, 100] + [100] * 100)
        report = self.run_report(clock=lambda: next(ticks))
        self.assertEqual("unknown", report["status"])
        self.assertIn("DEADLINE_EXCEEDED", json.dumps(report))

    def test_timeout_budget(self):
        ticks = iter([0, 2])
        self.assertEqual(1, health.Budget(3, lambda: next(ticks)).remaining(10))

    def test_no_retries(self):
        fake = FakeAdapter(config())
        fake.responses["api", "/api/auth/me"] = health.ProbeError("HTTP_TIMEOUT")
        self.run_report(fake=fake)
        self.assertEqual(1, fake.calls.count(("http", "api", "/api/auth/me", False)))

    def test_injection_project_rejected(self):
        for value in ("demo;echo secret", "$(id)", "../demo", "demo\n", "", "A"):
            with self.subTest(value=value), self.assertRaises(health.ProbeError):
                config(project=value)

    def test_remote_url_not_a_config_field(self):
        with self.assertRaises(health.ProbeError):
            config(api_url="https://external.example/")

    def test_port_rejected(self):
        for value in (True, -1, 0, 65536, "80"):
            with self.subTest(value=value), self.assertRaises(health.ProbeError):
                config(api_port=value)

    def test_disabled_required_rejected(self):
        with self.assertRaises(health.ProbeError):
            config(nlp_required=True)

    def test_nlp_needs_explicit_budget(self):
        with self.assertRaises(health.ProbeError):
            config(nlp_enabled=True)

    def test_route_cannot_inject(self):
        with self.assertRaises(health.ProbeError):
            config(base_path="/admin/")

    def test_edge_requires_distinct_project(self):
        with self.assertRaises(health.ProbeError):
            config(edge_enabled=True, edge_project="demo", edge_server_name="demo.example")

    def test_edge_host_injection_rejected(self):
        with self.assertRaises(health.ProbeError):
            config(edge_enabled=True, edge_project="edge", edge_server_name="demo\r\nSecret: x")

    def test_json_schema_fields(self):
        report = json.loads(json.dumps(self.run_report()))
        self.assertEqual({"schema_version", "reason", "started_at", "finished_at", "duration_ms",
                          "project", "access_mode", "base_path", "status", "exit_code",
                          "services", "connections", "unverified", "assessment", "license_review_complete"}, set(report))
        for value in report["services"].values():
            self.assertIn(value["status"], health.STATUSES)
        self.assertFalse(report["license_review_complete"])

    def test_secrets_errors_and_response_not_echoed(self):
        fake = FakeAdapter(config())
        fake.states["api"] = health.ProbeError("password=synthetic-token /private/home/person")
        fake.responses["web", "/api/auth/me"] = (401, "application/json",
                                               b'{"code":"UNAUTHENTICATED","token":"synthetic-token"}')
        report = self.run_report(fake=fake)
        output = json.dumps(report) + health.summary(report)
        self.assertNotIn("synthetic-token", output)
        self.assertNotIn("/private/home", output)
        self.assertIn("PROBE_FAILED", output)

    def test_f19_scope_remains_unverified(self):
        report = self.run_report()
        for item in ("HTTP_DRAIN", "BACKGROUND_DRAIN", "DB_PDF_CONSISTENCY", "OTHER_WRITERS"):
            self.assertIn(item, report["unverified"])

    def test_config_duplicate(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "config.json"
            path.write_text('{"project":"a","project":"b"}', encoding="utf-8")
            with self.assertRaisesRegex(health.ProbeError, "DUPLICATE"):
                health.load_config(path)

    def test_config_limit(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "config.json"
            path.write_bytes(b" " * 16385)
            with self.assertRaisesRegex(health.ProbeError, "TOO_LARGE"):
                health.load_config(path)

    def test_invalid_utf8_config(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "config.json"
            path.write_bytes(b"\xff")
            with self.assertRaises(health.ProbeError):
                health.load_config(path)

    def test_cli_error_does_not_echo_argument(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            self.assertEqual(2, health.main(["--token=synthetic-secret"]))
        self.assertNotIn("synthetic-secret", output.getvalue())

    def test_cli_gate_without_real_adapter_calls(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "config.json"
            path.write_text('{"project":"demo"}', encoding="utf-8")
            with patch.object(health.LocalAdapter, "prepare", side_effect=AssertionError), \
                 contextlib.redirect_stdout(io.StringIO()) as output:
                self.assertEqual(2, health.main(["--config", str(path)]))
            self.assertEqual("unknown", json.loads(output.getvalue())["status"])


class AdapterTests(unittest.TestCase):
    def adapter(self, responses):
        calls = []
        responses = iter(responses)
        def runner(argv, timeout):
            calls.append(argv)
            value = next(responses)
            if isinstance(value, Exception):
                raise value
            return value
        adapter = health.LocalAdapter(config(), health.Budget(45), runner=runner)
        adapter.assert_stable = lambda value: None
        return adapter, calls

    def test_local_context(self):
        adapter, calls = self.adapter([(0, b"unix:///var/run/docker.sock\n")])
        with patch.dict(os.environ, {}, clear=True):
            adapter.prepare()
        self.assertEqual(["docker", "context", "inspect", "--format",
                          "{{.Endpoints.docker.Host}}"], calls[0])

    def test_remote_context_rejected(self):
        adapter, _ = self.adapter([(0, b"tcp://remote:2375")])
        with patch.dict(os.environ, {}, clear=True), self.assertRaises(health.ProbeError):
            adapter.prepare()

    def test_env_remote_selector(self):
        adapter, calls = self.adapter([])
        with patch.dict(os.environ, {"DOCKER_HOST": "tcp://remote"}), self.assertRaises(health.ProbeError):
            adapter.prepare()
        self.assertEqual([], calls)

    def test_container_label_identity(self):
        adapter, calls = self.adapter([(0, b"a" * 64), (0, json.dumps(state()).encode())])
        self.assertEqual("a" * 64, adapter.container("api")["id"])
        self.assertIn("label=com.docker.compose.project=demo", calls[0])
        self.assertNotIn(".Config.Env", calls[1][-2])

    def test_container_wrong_label(self):
        adapter, _ = self.adapter([(0, b"a" * 64),
                                  (0, json.dumps(state(project="other")).encode())])
        with self.assertRaisesRegex(health.ProbeError, "DOCKER_INVALID"):
            adapter.container("api")

    def test_container_malformed(self):
        adapter, _ = self.adapter([(0, b"a" * 64), (0, b"invalid")])
        with self.assertRaisesRegex(health.ProbeError, "DOCKER_INVALID"):
            adapter.container("api")

    def test_container_wrong_boolean_type(self):
        adapter, _ = self.adapter([(0, b"a" * 64), (0, json.dumps(state(running="true")).encode())])
        with self.assertRaises(health.ProbeError):
            adapter.container("api")

    def test_container_multiple(self):
        adapter, _ = self.adapter([(0, b"a" * 64 + b"\n" + b"b" * 64)])
        with self.assertRaisesRegex(health.ProbeError, "AMBIGUOUS"):
            adapter.container("api")

    def test_container_missing(self):
        adapter, _ = self.adapter([(0, b"")])
        with self.assertRaisesRegex(health.ProbeError, "MISSING"):
            adapter.container("api")

    def test_binding_mismatch_no_http(self):
        adapter, _ = self.adapter([])
        adapter.http = lambda *args: self.fail("must not request")
        with self.assertRaisesRegex(health.ProbeError, "BINDING_MISMATCH"):
            adapter.request(state(), 1234, "/api/auth/me")

    def test_binding_missing_port(self):
        adapter, _ = self.adapter([])
        with self.assertRaisesRegex(health.ProbeError, "PORT_NOT_CONFIGURED"):
            adapter.request(state(), None, "/api/auth/me")

    def test_binding_local_only(self):
        adapter, _ = self.adapter([])
        s = state(ports={"8080/tcp": [{"HostIp": "0.0.0.0", "HostPort": "18080"}]})
        with self.assertRaises(health.ProbeError):
            adapter.request(s, 18080, "/api/auth/me")

    def test_sql_fixed_and_no_password_expansion_on_host(self):
        adapter, calls = self.adapter([(0, b"1\n")])
        self.assertTrue(adapter.probe_db(state("db"), sql=True))
        self.assertEqual(["docker", "exec", "a" * 64, "sh", "-c", health.SQL], calls[0])
        self.assertIn("SELECT 1", calls[0][-1])
        self.assertIn("default_transaction_read_only=on", calls[0][-1])
        self.assertIn('$POSTGRES_PASSWORD', calls[0][-1])
        self.assertNotIn("backup", calls[0])

    def test_sql_failure(self):
        adapter, _ = self.adapter([(1, b"private diagnostic")])
        self.assertFalse(adapter.probe_db(state("db"), sql=True))

    def test_nlp_small_schema(self):
        adapter, calls = self.adapter([(0, json.dumps(
            {"status": 200, "type": "application/json", "body": NLP[2].decode()}).encode())])
        self.assertEqual(NLP, adapter.probe_nlp(state("nlp")))
        self.assertNotIn("app.main", calls[0][-1])

    def test_nlp_malformed(self):
        adapter, _ = self.adapter([(0, b"[]")])
        with self.assertRaises(health.ProbeError):
            adapter.probe_nlp(state("nlp"))

    def test_output_timeout_is_preserved(self):
        adapter, _ = self.adapter([health.ProbeError("COMMAND_TIMEOUT")])
        with self.assertRaisesRegex(health.ProbeError, "COMMAND_TIMEOUT"):
            adapter.container("api")


class HttpParsingTests(unittest.TestCase):
    def test_plain(self):
        self.assertEqual((200, "text/plain", b"ok"),
                         health.decode_http(b"HTTP/1.0 200 OK\r\nContent-Type: text/plain\r\n\r\nok"))

    def test_chunked(self):
        self.assertEqual(b"ok", health.decode_http(
            b"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nok\r\n0\r\n\r\n")[2])

    def test_redirect_refused(self):
        parsed = health.decode_http(
            b"HTTP/1.0 302 Found\r\nLocation: https://external.example/\r\n\r\n")
        self.assertEqual(302, parsed[0])
        check = health.check_response(parsed, "api")
        self.assertEqual(("unhealthy", "REDIRECT_REFUSED"), (check["status"], check["reason"]))

    def test_invalid(self):
        with self.assertRaises(health.ProbeError):
            health.decode_http(b"invalid")

    def test_truncated_body(self):
        with self.assertRaises(health.ProbeError):
            health.decode_http(b"HTTP/1.0 200 OK\r\nContent-Length: 100\r\n\r\nok")

    def test_header_limit(self):
        with self.assertRaises(health.ProbeError):
            health.decode_http(b"HTTP/1.0 200 OK\r\nX: " + b"a" * 17000 + b"\r\n\r\n")

    def test_compressed_body_rejected(self):
        with self.assertRaisesRegex(health.ProbeError, "ENCODING_UNSUPPORTED"):
            health.decode_http(b"HTTP/1.0 200 OK\r\nContent-Encoding: gzip\r\n\r\nok")

class BoundedExecutionTests(unittest.TestCase):
    def process(self, data, running=False):
        class FakeProcess:
            pid = 987654
            returncode = 0
            stdout = io.BytesIO(data)
            def poll(self):
                return None if running else 0
            def wait(self, **kwargs):
                return 0
            def kill(self):
                pass
        return FakeProcess()

    def test_bounded_stdout(self):
        proc = self.process(b"safe")
        with patch.object(health.subprocess, "Popen", return_value=proc) as launch:
            self.assertEqual((0, b"safe"), health.run_bounded(["docker", "synthetic"], 2))
        self.assertFalse(launch.call_args.kwargs["shell"])
        self.assertIs(launch.call_args.kwargs["stderr"], health.subprocess.DEVNULL)

    def test_output_cap_kills_owned_process_only(self):
        proc = self.process(b"x" * (health.OUTPUT_LIMIT + 1))
        with patch.object(health.subprocess, "Popen", return_value=proc), \
             patch.object(health.os, "killpg", create=True) as kill, \
             patch.object(proc, "kill") as win_kill, \
             self.assertRaisesRegex(health.ProbeError, "OUTPUT_TOO_LARGE"):
            health.run_bounded(["docker", "synthetic"], 2)
        if os.name == "posix":
            kill.assert_called_once_with(proc.pid, health.signal.SIGKILL)
        else:
            # Completed fake child needs no Windows kill.
            kill.assert_not_called()
            win_kill.assert_not_called()

    def test_process_timeout(self):
        proc = self.process(b"", running=True)
        with patch.object(health.subprocess, "Popen", return_value=proc), \
             patch.object(health.time, "monotonic", side_effect=[0, 100]), \
             patch.object(health.os, "killpg", create=True) as kill, \
             patch.object(proc, "kill") as win_kill, \
             self.assertRaisesRegex(health.ProbeError, "COMMAND_TIMEOUT"):
            health.run_bounded(["docker", "synthetic"], 1)
        if os.name == "posix":
            kill.assert_called_once_with(proc.pid, health.signal.SIGKILL)
        else:
            win_kill.assert_called_once()

    def test_command_unavailable_sanitized(self):
        with patch.object(health.subprocess, "Popen", side_effect=OSError("/private/secret")), \
             self.assertRaisesRegex(health.ProbeError, "^COMMAND_UNAVAILABLE$"):
            health.run_bounded(["docker", "synthetic"], 1)

    def test_wire_size_limit(self):
        with self.assertRaisesRegex(health.ProbeError, "RESPONSE_TOO_LARGE"):
            health.decode_http(b"x" * (health.BODY_LIMIT + 16385))

    def test_large_body_with_content_length(self):
        body = b"x" * (health.BODY_LIMIT + 1)
        with self.assertRaises(health.ProbeError):
            health.decode_http(b"HTTP/1.0 200 OK\r\nContent-Length: 65537\r\n\r\n" + body)

    def test_json_config_non_object(self):
        with self.assertRaises(health.ProbeError):
            health.Config.parse([])

    def test_nlp_oversized_wire_body(self):
        cfg = config()
        def runner(argv, timeout):
            return 0, json.dumps({"status": 200, "type": "application/json",
                                  "body": "x" * 65537}).encode()
        adapter = health.LocalAdapter(cfg, health.Budget(45), runner=runner)
        adapter.assert_stable = lambda value: None
        with self.assertRaisesRegex(health.ProbeError, "RESPONSE_TOO_LARGE"):
            adapter.probe_nlp(state("nlp"))

    def test_json_response_no_arbitrary_output_fields(self):
        fake = FakeAdapter(config())
        fake.states["api"]["secret"] = "synthetic-credential"
        report = HealthTests().run_report(fake=fake)
        self.assertNotIn("synthetic-credential", json.dumps(report))

    def test_web_missing_healthy_proxy_not_overall_healthy(self):
        fake = FakeAdapter(config())
        fake.states["web"] = health.ProbeError("CONTAINER_MISSING")
        report = HealthTests().run_report(fake=fake)
        self.assertEqual("unhealthy", report["status"])

    def test_host_http_fixed_loopback_no_proxy(self):
        class Socket:
            def __init__(self):
                self.chunks = iter([b"HTTP/1.0 200 OK\r\n\r\nok", b""])
                self.request = None
                self.address = None
            def settimeout(self, value):
                pass
            def connect(self, value):
                self.address = value
            def sendall(self, value):
                self.request = value
            def recv(self, size):
                return next(self.chunks)
            def close(self):
                pass
        sock = Socket()
        with patch.object(health.socket, "socket", return_value=sock):
            response = health.local_http(18081, "/healthz", 2)
        self.assertEqual(("127.0.0.1", 18081), sock.address)
        self.assertEqual(b"ok", response[2])
        self.assertNotIn(b"Authorization", sock.request)
        self.assertNotIn(b"Cookie", sock.request)

    def test_tls_verification_failure_closed(self):
        sock = unittest.mock.Mock()
        ctx = unittest.mock.Mock()
        ctx.wrap_socket.side_effect = health.ssl.SSLError("private certificate details")
        with patch.object(health.socket, "socket", return_value=sock), \
             patch.object(health.ssl, "create_default_context", return_value=ctx) as create, \
             self.assertRaisesRegex(health.ProbeError, "^TLS_FAILED$"):
            health.local_http(18443, "/", 2, server_name="demo.example")
        create.assert_called_once_with(cafile=None)
        ctx.wrap_socket.assert_called_once_with(sock, server_hostname="demo.example")
        sock.close.assert_called_once()

    def test_http_connection_refused_sanitized(self):
        sock = unittest.mock.Mock()
        sock.connect.side_effect = ConnectionRefusedError("sensitive address")
        with patch.object(health.socket, "socket", return_value=sock), \
             self.assertRaisesRegex(health.ProbeError, "^HTTP_CONNECTION_FAILED$"):
            health.local_http(18080, "/api/auth/me", 2)

    def test_config_timeouts_bounded(self):
        for settings in ({"timeout_seconds": 11}, {"deadline_seconds": 121},
                         {"deadline_seconds": True}):
            with self.subTest(settings=settings), self.assertRaises(health.ProbeError):
                config(**settings)

    def test_exit_codes(self):
        self.assertEqual({"healthy": 0, "unhealthy": 1, "unknown": 2, "degraded": 3},
                         health.EXIT_CODES)

class InputAndCancellationTests(unittest.TestCase):
    def test_non_regular_config_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "config.json"
            path.write_text('{"project":"demo"}', encoding="utf-8")
            with patch.object(health.stat, "S_ISREG", return_value=False), self.assertRaises(health.ProbeError):
                health.load_config(path)

    def test_deep_config_sanitized(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "config.json"
            path.write_text("[" * 1100 + "]" * 1100, encoding="utf-8")
            with self.assertRaises(health.ProbeError):
                health.load_config(path)

    def test_interruption_reaps_only_owned_process(self):
        class Process:
            pid = 987654
            stdout = io.BytesIO(b"")
            def poll(self):
                return None
            def wait(self, **kwargs):
                return 0
            def kill(self):
                pass
        proc = Process()
        with patch.object(health.subprocess, "Popen", return_value=proc), \
             patch.object(health.time, "monotonic", side_effect=[0, KeyboardInterrupt()]), \
             patch.object(health.os, "killpg", create=True) as kill, \
             patch.object(proc, "kill") as win_kill, self.assertRaises(KeyboardInterrupt):
            health.run_bounded(["docker", "synthetic"], 1)
        if os.name == "posix":
            kill.assert_called_once_with(proc.pid, health.signal.SIGKILL)
        else:
            win_kill.assert_called_once()


class CliCancellationTests(unittest.TestCase):
    def test_interrupt_is_not_config_failure(self):
        with patch.object(health, "load_config", side_effect=KeyboardInterrupt), contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(2, health.main(["--config", "synthetic.json"]))
        self.assertEqual("INTERRUPTED", json.loads(output.getvalue())["reason"])

    def test_config_symlink_rejected_without_open(self):
        with patch.object(health.Path, "is_symlink", return_value=True), patch.object(health.os, "open") as opened, self.assertRaises(health.ProbeError):
            health.load_config("synthetic.json")
        opened.assert_not_called()

class FinalReviewTests(unittest.TestCase):
    def test_empty_required_checks_unknown(self):
        self.assertEqual("unknown", health.combine({}))
        self.assertEqual("unknown", health.combine({"optional": health.result(
            "healthy", "SYNTHETIC", required=False)}))

    def test_empty_required_services_unknown(self):
        self.assertEqual("unknown", health.aggregate({}))

    def test_required_disabled_unknown(self):
        services = HealthTests().run_report()["services"]
        services["api"].update(enabled=False, status="disabled")
        self.assertEqual("unknown", health.aggregate(services))

    def test_missing_required_service_unknown(self):
        services = HealthTests().run_report()["services"]
        del services["api"]
        self.assertEqual("unknown", health.aggregate(services))

    def test_instance_changed_rejected_before_http(self):
        adapter = health.LocalAdapter(config(), health.Budget(45))
        adapter.container = lambda service: state(id="b" * 64)
        adapter.http = lambda *args: self.fail("HTTP must not start")
        with self.assertRaisesRegex(health.ProbeError, "INSTANCE_CHANGED"):
            adapter.request(state(), 18080, "/api/auth/me")

    def test_restart_same_id_rejected(self):
        adapter = health.LocalAdapter(config(), health.Budget(45))
        adapter.container = lambda service: state(restart_count=1)
        with self.assertRaisesRegex(health.ProbeError, "INSTANCE_CHANGED"):
            adapter.assert_stable(state())

    def test_started_at_change_rejected(self):
        adapter = health.LocalAdapter(config(), health.Budget(45))
        adapter.container = lambda service: state(started_at="2026-11-24T12:00:00Z")
        with self.assertRaisesRegex(health.ProbeError, "INSTANCE_CHANGED"):
            adapter.assert_stable(state())

    def test_instance_change_after_http_rejected(self):
        adapter = health.LocalAdapter(config(), health.Budget(45), http=lambda *args: API)
        snapshots = iter([state(), state(id="b" * 64)])
        adapter.container = lambda service: next(snapshots)
        with self.assertRaisesRegex(health.ProbeError, "INSTANCE_CHANGED"):
            adapter.request(state(), 18080, "/api/auth/me")

    def test_matching_port_and_response_not_identity_proof(self):
        adapter = health.LocalAdapter(config(), health.Budget(45), http=lambda *args: API)
        adapter.container = lambda service: state()
        observed = adapter.request(state(), 18080, "/api/auth/me")
        result = health.check_response(observed, "api")
        self.assertEqual("unknown", result["status"])
        self.assertEqual("HTTP_ORIGIN_UNVERIFIED", result["reason"])
        self.assertEqual("healthy", result["contract_status"])

    def test_wrong_origin_failing_response_not_attributed(self):
        observed = health.HttpObservation((500, "application/json", b"{}"))
        result = health.check_response(observed, "api")
        self.assertEqual("unknown", result["status"])
        self.assertEqual("unhealthy", result["contract_status"])

    def test_unproven_edge_upstream_never_healthy(self):
        cfg = config(access_mode="edge", edge_enabled=True, edge_required=True,
                     edge_project="demo-edge", edge_server_name="demo.example", edge_port=8443)
        fake = FakeAdapter(cfg)
        original = fake.request
        fake.request = lambda *args, **kwargs: health.HttpObservation(original(*args, **kwargs))
        report = HealthTests().run_report(cfg, fake)
        self.assertEqual("unknown", report["status"])
        self.assertEqual("unknown", report["connections"]["edge_web"]["status"])
        self.assertEqual("unknown", report["connections"]["web_api"]["status"])

    def test_db_change_after_exec_does_not_report_success(self):
        adapter = health.LocalAdapter(config(), health.Budget(45), runner=lambda *args: (0, b"1"))
        original = state("db")
        snapshots = iter([original, state("db", restart_count=1)])
        adapter.container = lambda service: next(snapshots)
        with self.assertRaisesRegex(health.ProbeError, "INSTANCE_CHANGED"):
            adapter.probe_db(original, sql=True)

    def test_nlp_change_after_exec_does_not_report_success(self):
        raw = json.dumps({"status": 200, "type": "application/json", "body": NLP[2].decode()}).encode()
        adapter = health.LocalAdapter(config(), health.Budget(45), runner=lambda *args: (0, raw))
        original = state("nlp")
        snapshots = iter([original, state("nlp", restart_count=1)])
        adapter.container = lambda service: next(snapshots)
        with self.assertRaisesRegex(health.ProbeError, "INSTANCE_CHANGED"):
            adapter.probe_nlp(original)

    def test_pinned_docker_endpoint(self):
        calls = []
        def runner(argv, timeout):
            calls.append(argv)
            return 0, b"unix:///var/run/docker.sock"
        adapter = health.LocalAdapter(config(), health.Budget(45), runner=runner)
        with patch.dict(os.environ, {}, clear=True):
            adapter.prepare()
            adapter.command(["ps", "--all"])
        self.assertEqual(["docker", "--host", "unix:///var/run/docker.sock", "ps", "--all"], calls[1])

    def test_remote_selector_added_after_prepare_rejected(self):
        adapter = health.LocalAdapter(config(), health.Budget(45), runner=lambda *args: (0, b"unix:///var/run/docker.sock"))
        with patch.dict(os.environ, {}, clear=True):
            adapter.prepare()
            os.environ["DOCKER_CONTEXT"] = "remote"
            with self.assertRaisesRegex(health.ProbeError, "REMOTE_DOCKER_SELECTOR"):
                adapter.command(["ps"])

    def test_html_comment_is_not_asset(self):
        response = (200, "text/html", b'<html><!-- <script src="/assets/a.js"> --></html>')
        self.assertEqual("unhealthy", health.check_response(response, "index")["status"])

    def test_html_wrong_tag_not_asset(self):
        response = (200, "text/html", b'<html><a href="/assets/a.js">x</a></html>')
        self.assertEqual("unhealthy", health.check_response(response, "index")["status"])

    def test_html_external_base_rejected(self):
        response = (200, "text/html", b'<html><base href="https://external.example/"><script src="/assets/a.js"></script></html>')
        self.assertEqual("unhealthy", health.check_response(response, "index")["status"])

    def test_html_external_asset_rejected(self):
        response = (200, "text/html", b'<html><script src="/assets/a.js"></script><script src="//external.example/x.js"></script></html>')
        self.assertEqual("unhealthy", health.check_response(response, "index")["status"])

    def test_html_path_traversal_asset_rejected(self):
        response = (200, "text/html", b'<html><script src="/assets/../other.js"></script></html>')
        self.assertEqual("unhealthy", health.check_response(response, "index")["status"])

    def test_html_encoded_asset_rejected(self):
        response = (200, "text/html", b'<html><script src="/assets/%2e%2e/x.js"></script></html>')
        self.assertEqual("unhealthy", health.check_response(response, "index")["status"])

    def test_error_schema_matches_success(self):
        report = HealthTests().run_report()
        for reason in ("CONFIG_INVALID", "INTERRUPTED", "INTERNAL_ERROR"):
            failure = health.error_report(reason)
            self.assertEqual(set(report), set(failure))
            self.assertEqual(("unknown", 2), (failure["status"], failure["exit_code"]))

    def test_unexpected_cli_exception_sanitized(self):
        with patch.object(health, "load_config", side_effect=RuntimeError("secret /private/path")), contextlib.redirect_stdout(io.StringIO()) as output:
            self.assertEqual(2, health.main(["--config", "synthetic.json"]))
        report = json.loads(output.getvalue())
        self.assertEqual("INTERNAL_ERROR", report["reason"])
        self.assertNotIn("secret", output.getvalue())
        self.assertNotIn("/private/path", output.getvalue())

    def test_tls_setup_consuming_budget_prevents_send(self):
        sock = unittest.mock.Mock()
        ctx = unittest.mock.Mock()
        ctx.wrap_socket.return_value = sock
        with patch.object(health.socket, "socket", return_value=sock), \
             patch.object(health.ssl, "create_default_context", return_value=ctx), \
             patch.object(health.time, "monotonic", side_effect=[0, 0, 100]), \
             self.assertRaisesRegex(health.ProbeError, "HTTP_TIMEOUT"):
            health.local_http(8443, "/", 3, server_name="demo.example")
        sock.sendall.assert_not_called()

    def test_default_cli_never_constructs_socket_or_process(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "config.json"
            path.write_text('{"project":"demo"}', encoding="utf-8")
            with patch.object(health.subprocess, "Popen") as process, patch.object(health.socket, "socket") as network, contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(2, health.main(["--config", str(path)]))
            process.assert_not_called()
            network.assert_not_called()


class ProbeBudgetTests(unittest.TestCase):
    def test_identity_checks_share_http_probe_budget(self):
        current = [0]
        seen = []
        budget = health.Budget(45, lambda: current[0])
        def http(port, path, timeout, *args):
            seen.append(timeout)
            return API
        adapter = health.LocalAdapter(config(), budget, http=http)
        def stable(value):
            current[0] = 2
        adapter.assert_stable = stable
        adapter.request(state(), 18080, "/api/auth/me")
        self.assertEqual([1], seen)
        self.assertIs(budget, adapter.budget)

    def test_required_failure_precedes_missing_required(self):
        self.assertEqual("unhealthy", health.aggregate({"api": {
            "enabled": True, "required": True, "status": "unhealthy"}}))
        self.assertEqual("unhealthy", health.combine({"one": health.result("unhealthy", "FAIL"),
                                                     "two": health.result("disabled", "BAD_STATE")}))


class RemainingBoundaryTests(unittest.TestCase):
    def test_network_config_paths_rejected_before_access(self):
        for path in ("//synthetic-server/config", "\\\\synthetic-server\\config"):
            with self.subTest(path=path), patch.object(health.os, "open") as opened, self.assertRaises(health.ProbeError):
                health.load_config(path)
            opened.assert_not_called()

    def test_unc_ca_rejected_before_stat(self):
        with patch.object(health.Path, "is_file") as stat_file, self.assertRaises(health.ProbeError):
            config(edge_enabled=True, edge_project="edge", edge_server_name="demo.example", edge_ca_file="//synthetic-server/ca.pem")
        stat_file.assert_not_called()

    def test_degraded_check_not_promoted_to_healthy(self):
        self.assertEqual("degraded", health.combine({"one": health.result("degraded", "SYNTHETIC")}))

    def test_duplicate_html_attribute_rejected(self):
        response = (200, "text/html", b'<html><script src="https://external.example/x" src="/assets/a.js"></script></html>')
        self.assertEqual("unhealthy", health.check_response(response, "index")["status"])



class OperationalAvailabilityTests(unittest.TestCase):
    def local_fake(self, cfg=None):
        cfg = cfg or config()
        fake = FakeAdapter(cfg)
        fake.states["web"]["ports"] = {
            "8080/tcp": [{"HostIp": "127.0.0.1", "HostPort": str(cfg.web_port)}]}
        fake.states["edge"].update(project=cfg.edge_project, ports={
            "8443/tcp": [{"HostIp": "127.0.0.1", "HostPort": str(cfg.edge_port)}]})
        def wire(port, path, timeout, server_name=None, ca_file=None):
            target = fake.states["edge" if server_name else "api" if port == cfg.api_port else "web"]
            return FakeAdapter.request(fake, target, port, path, bool(server_name))
        local = health.LocalAdapter(cfg, health.Budget(45),
                                    runner=lambda *a: (0, b"unix:///var/run/docker.sock"),
                                    http=wire)
        local.container = fake.container
        fake.prepare = local.prepare
        fake.request = local.request
        return cfg, fake, local

    def run_report(self, cfg=None, fake=None):
        with patch.dict(os.environ, {}, clear=True):
            return HealthTests().run_report(cfg, fake)

    def test_required_operational_healthy_with_origin_unverified(self):
        cfg, fake, _ = self.local_fake()
        report = self.run_report(cfg, fake)
        self.assertEqual(("healthy", 0), (report["status"], report["exit_code"]))
        check = report["services"]["api"]["checks"]["endpoint"]
        self.assertEqual("stable_local_binding", check["container_response_association"])
        self.assertEqual("healthy", check["contract_status"])
        self.assertFalse(check["origin_verified"])
        self.assertEqual("unverified", check["origin_level"])
        self.assertFalse(report["assessment"]["strong_http_origin_verified"])

    def test_unprepared_adapter_not_operational_evidence(self):
        local = health.LocalAdapter(config(), health.Budget(45), http=lambda *a: API)
        local.container = lambda name: state()
        check = health.check_response(local.request(state(), 18080, "/api/auth/me"), "api")
        self.assertEqual("unknown", check["status"])
        self.assertEqual("unverified", check["container_response_association"])

    def test_same_response_impostor_cannot_claim_authenticated_identity(self):
        cfg, fake, local = self.local_fake()
        # Identical wire content cannot distinguish an impostor on a compromised host.
        local.http = lambda *a: API
        with patch.dict(os.environ, {}, clear=True):
            local.prepare()
            check = health.check_response(local.request(fake.states["api"], cfg.api_port, "/api/auth/me"), "api")
        self.assertEqual("healthy", check["status"])
        self.assertFalse(check["origin_verified"])
        self.assertFalse(check["f19_restart_verified"])
        self.assertEqual("unverified", check["origin_level"])

    def test_wrong_json_is_operational_failure(self):
        cfg, fake, _ = self.local_fake()
        fake.responses["api", "/api/auth/me"] = (401, "application/json", b"not-json")
        report = self.run_report(cfg, fake)
        self.assertEqual("unhealthy", report["status"])
        self.assertFalse(report["services"]["api"]["checks"]["endpoint"]["origin_verified"])

    def test_wrong_content_type_is_failure(self):
        cfg, fake, _ = self.local_fake()
        fake.responses["api", "/api/auth/me"] = (401, "text/html", API[2])
        self.assertEqual("unhealthy", self.run_report(cfg, fake)["status"])

    def test_healthz_wrong_type_rejected(self):
        self.assertEqual("unhealthy", health.check_response(
            (200, "text/html", b"ok"), "web_health")["status"])

    def test_operational_port_mismatch_blocks(self):
        cfg, fake, _ = self.local_fake()
        fake.states["api"]["ports"]["8080/tcp"][0]["HostPort"] = "19999"
        report = self.run_report(cfg, fake)
        self.assertEqual("unknown", report["status"])
        self.assertEqual("TARGET_BINDING_MISMATCH",
                         report["services"]["api"]["checks"]["endpoint"]["reason"])

    def test_restart_during_real_request_correlation_refused(self):
        cfg, fake, local = self.local_fake()
        original = local.http
        def response(*a):
            if a[0] != cfg.api_port:
                return original(*a)
            fake.states["api"]["restart_count"] += 1
            return API
        local.http = response
        report = self.run_report(cfg, fake)
        self.assertEqual("unknown", report["status"])
        self.assertEqual("INSTANCE_CHANGED", report["services"]["api"]["checks"]["endpoint"]["reason"])

    def test_replacement_during_real_request_correlation_refused(self):
        cfg, fake, local = self.local_fake()
        original = local.http
        def response(*a):
            if a[0] != cfg.api_port:
                return original(*a)
            fake.states["api"]["id"] = "b" * 64
            return API
        local.http = response
        report = self.run_report(cfg, fake)
        self.assertEqual("INSTANCE_CHANGED", report["services"]["api"]["checks"]["endpoint"]["reason"])

    def test_missing_required_not_promoted(self):
        cfg, fake, _ = self.local_fake()
        fake.states["db"] = health.ProbeError("CONTAINER_MISSING")
        self.assertEqual("unhealthy", self.run_report(cfg, fake)["status"])

    def test_sql_not_checked_not_promoted(self):
        cfg, fake, _ = self.local_fake(config(db_sql=False))
        self.assertEqual("unknown", self.run_report(cfg, fake)["status"])

    def test_optional_failure_degraded(self):
        cfg, fake, _ = self.local_fake(config(nlp_enabled=True, nlp_startup_grace_seconds=180))
        fake.states["nlp"] = health.ProbeError("CONTAINER_MISSING")
        self.assertEqual(("degraded", 3), (
            self.run_report(cfg, fake)["status"], self.run_report(cfg, fake)["exit_code"]))

    def test_known_required_failure_not_hidden_by_unknown(self):
        cfg, fake, _ = self.local_fake()
        fake.states["db"].update(status="exited", running=False)
        fake.states["api"] = health.ProbeError("DOCKER_FAILED")
        self.assertEqual("unhealthy", self.run_report(cfg, fake)["status"])

    def test_web_available_proxy_unhealthy_is_degraded(self):
        cfg, fake, _ = self.local_fake()
        fake.responses["web", "/api/auth/me"] = (502, "text/html", b"bad")
        report = self.run_report(cfg, fake)
        self.assertEqual("healthy", report["services"]["web"]["status"])
        self.assertEqual("degraded", report["status"])

    def test_edge_tls_peer_is_not_upstream_identity(self):
        cfg = config(access_mode="edge", base_path="/portal/", edge_enabled=True,
                     edge_required=True, edge_project="demo-edge",
                     edge_port=18443, edge_server_name="demo.example")
        cfg, fake, _ = self.local_fake(cfg)
        fake.states["edge"]["health"] = None
        report = self.run_report(cfg, fake)
        check = report["services"]["edge"]["checks"]["endpoint"]
        self.assertEqual("healthy", report["status"])
        self.assertTrue(check["tls_peer_verified"])
        self.assertFalse(check["origin_verified"])
        self.assertIn("PROXY_UPSTREAM_IDENTITY", report["unverified"])

    def test_f19_never_inherits_operational_health(self):
        cfg, fake, _ = self.local_fake()
        report = self.run_report(cfg, fake)
        self.assertEqual("healthy", report["status"])
        for key in ("f19_restart_verified", "shutdown_verified", "db_pdf_consistency_verified",
                    "business_functions_verified", "snapshot_atomic"):
            self.assertIs(False, report["assessment"][key])
        self.assertIn("HTTP_DRAIN", report["unverified"])

    def test_nlp_approved_match_separate_from_quality(self):
        cfg = config(nlp_enabled=True, nlp_startup_grace_seconds=180,
                     nlp_expected_fingerprint="synthetic")
        report = self.run_report(cfg, FakeAdapter(cfg))
        check = report["services"]["nlp"]["checks"]["endpoint"]
        self.assertEqual("healthy", check["status"])
        self.assertEqual("matched", check["fingerprint_match"])
        self.assertFalse(check["business_functions_verified"])

    def test_nlp_approved_mismatch_fails_without_value_echo(self):
        cfg = config(nlp_enabled=True, nlp_required=True, nlp_startup_grace_seconds=180,
                     nlp_expected_fingerprint="approved-fixture")
        report = self.run_report(cfg, FakeAdapter(cfg))
        self.assertEqual("unhealthy", report["status"])
        check = report["services"]["nlp"]["checks"]["endpoint"]
        self.assertEqual("mismatch", check["fingerprint_match"])
        self.assertNotIn("approved-fixture", json.dumps(report))

    def test_nlp_unapproved_match_stays_unverified(self):
        check = health.check_response(NLP, "nlp")
        self.assertEqual("healthy", check["status"])
        self.assertEqual("unverified", check["fingerprint_match"])

    def test_fingerprint_config_validation(self):
        for value in ("", " ", True, "x"*129, "../input"):
            with self.subTest(value=value), self.assertRaises(health.ProbeError):
                config(nlp_enabled=True, nlp_startup_grace_seconds=180,
                       nlp_expected_fingerprint=value)
        with self.assertRaises(health.ProbeError):
            config(nlp_expected_fingerprint="synthetic")

    def test_added_fields_roundtrip_and_failure_schema(self):
        cfg, fake, _ = self.local_fake()
        report = self.run_report(cfg, fake)
        self.assertEqual(report, json.loads(json.dumps(report)))
        self.assertEqual(set(report), set(health.error_report("CONFIG_INVALID")))
        self.assertEqual("availability_contracts_only", report["assessment"]["scope"])
        self.assertIn("origin=unverified; association=stable_local_binding", health.summary(report))

    def test_state_facts_include_start_time(self):
        report = self.run_report()
        self.assertEqual(state()["started_at"], report["services"]["api"]["container"]["started_at"])



class RedirectWireRegressionTests(unittest.TestCase):
    @staticmethod
    def wire(code=302, body=b"", headers=b""):
        return (b"HTTP/1.1 " + str(code).encode() + b" Synthetic\r\n" + headers +
                b"Content-Length: " + str(len(body)).encode() + b"\r\n\r\n" + body)

    def pipeline(self, overrides=None, connect_error=None, cfg=None, nlp=None):
        cfg, fake, local = OperationalAvailabilityTests().local_fake(cfg)
        local.http = health.local_http
        overrides = overrides or {}
        if nlp is not None:
            fake.nlp = health.decode_http(nlp)
        connections, requests = [], []
        def default(port, path):
            if path.endswith("api/auth/me"):
                return self.wire(401, API[2], b"Content-Type: application/json\r\n")
            if path.endswith("healthz"):
                return self.wire(200, b"ok\n", b"Content-Type: text/plain\r\n")
            return self.wire(200, b'<html><script src="/assets/app.js"></script></html>',
                             b"Content-Type: text/html\r\n")
        class Socket:
            def __init__(self):
                self.address = None
                self.payload = b""
            def settimeout(self, value):
                pass
            def connect(self, address):
                connections.append(address)
                if connect_error:
                    raise connect_error
                self.address = address
            def sendall(self, request):
                requests.append(request)
                path = request.split(b" ", 2)[1].decode()
                key = (self.address[1], path)
                self.payload = overrides.get(key, default(*key))
            def recv(self, size):
                data, self.payload = self.payload[:size], self.payload[size:]
                return data
            def close(self):
                pass
        with patch.dict(os.environ, {}, clear=True), \
             patch.object(health.socket, "socket", side_effect=lambda *a: Socket()), \
             patch.object(health.subprocess, "Popen", side_effect=AssertionError("process forbidden")):
            report = health.collect(cfg, fake, execute=True, utc=lambda: NOW)
        return report, connections, requests

    def redirect(self, code, **kwargs):
        raw = self.wire(code, headers=b"Location: https://redirect.invalid/private-token\r\n")
        return self.pipeline({(18080, "/api/auth/me"): raw}, **kwargs)

    def assert_redirect(self, code):
        report, _, _ = self.redirect(code)
        check = report["services"]["api"]["checks"]["endpoint"]
        self.assertEqual(("unhealthy", "REDIRECT_REFUSED", code),
                         (check["status"], check["reason"], check["http_status"]))
        self.assertEqual(("unhealthy", 1), (report["status"], report["exit_code"]))
        self.assertEqual(check["status"], health.check_response((code, "", b""), "api")["status"])

    def test_wire_301_unhealthy(self):
        self.assert_redirect(301)

    def test_wire_302_location_unhealthy(self):
        self.assert_redirect(302)

    def test_wire_307_unhealthy(self):
        self.assert_redirect(307)

    def test_wire_308_unhealthy(self):
        self.assert_redirect(308)

    def test_wire_api_401_preserved(self):
        report, _, _ = self.pipeline()
        self.assertEqual(("healthy", 0), (report["status"], report["exit_code"]))
        self.assertEqual(401, report["services"]["api"]["checks"]["endpoint"]["http_status"])

    def test_wire_web_healthz_200_preserved(self):
        report, _, _ = self.pipeline()
        self.assertEqual("healthy", report["services"]["web"]["checks"]["endpoint"]["status"])

    def test_wire_wrong_contract_unhealthy(self):
        raw = self.wire(401, b'{"code":"WRONG"}', b"Content-Type: application/json\r\n")
        report, _, _ = self.pipeline({(18080, "/api/auth/me"): raw})
        self.assertEqual("unhealthy", report["services"]["api"]["checks"]["endpoint"]["status"])

    def test_wire_connection_failure_unknown(self):
        report, _, _ = self.pipeline(connect_error=ConnectionRefusedError("synthetic"))
        self.assertEqual(("unknown", 2), (report["status"], report["exit_code"]))
        self.assertEqual("HTTP_CONNECTION_FAILED", report["services"]["api"]["checks"]["endpoint"]["reason"])

    def test_wire_bad_status_line_unknown(self):
        report, _, _ = self.pipeline({(18080, "/api/auth/me"): b"invalid status\r\n\r\n"})
        self.assertEqual("unknown", report["status"])
        self.assertEqual("HTTP_INVALID", report["services"]["api"]["checks"]["endpoint"]["reason"])

    def test_wire_truncated_body_unknown(self):
        raw = b"HTTP/1.1 302 Found\r\nContent-Length: 10\r\n\r\nx"
        report, _, _ = self.pipeline({(18080, "/api/auth/me"): raw})
        self.assertEqual(("unknown", 2), (report["status"], report["exit_code"]))

    def test_wire_incomplete_headers_unknown(self):
        report, _, _ = self.pipeline({(18080, "/api/auth/me"): b"HTTP/1.1 302 Found\r\n"})
        self.assertEqual("HTTP_INVALID", report["services"]["api"]["checks"]["endpoint"]["reason"])
        self.assertEqual("unknown", report["status"])

    def test_wire_no_redirect_request(self):
        report, connections, requests = self.redirect(302)
        self.assertEqual("unhealthy", report["status"])
        self.assertEqual(4, len(connections))
        self.assertTrue(all(host == "127.0.0.1" for host, _ in connections))
        self.assertFalse(any(b"redirect.invalid" in request for request in requests))

    def test_wire_location_and_body_never_output(self):
        marker = b"https://redirect.invalid/private-token"
        raw = self.wire(302, marker, b"Location: " + marker + b"\r\n")
        report, _, _ = self.pipeline({(18080, "/api/auth/me"): raw})
        with patch.object(health, "load_config", return_value=config()), \
             patch.object(health, "collect", return_value=report), \
             contextlib.redirect_stdout(io.StringIO()) as stdout, \
             contextlib.redirect_stderr(io.StringIO()) as stderr:
            self.assertEqual(1, health.main(["--config", "synthetic.json", "--execute-local"]))
        output = stdout.getvalue() + stderr.getvalue() + health.summary(report)
        self.assertNotIn("redirect.invalid", output)
        self.assertNotIn("private-token", output)
        self.assertNotIn("Location", output)

    def test_wire_redirect_body_limit_unknown(self):
        raw = self.wire(302, b"x" * (health.BODY_LIMIT + 1))
        report, _, _ = self.pipeline({(18080, "/api/auth/me"): raw})
        self.assertEqual("RESPONSE_TOO_LARGE", report["services"]["api"]["checks"]["endpoint"]["reason"])
        self.assertEqual("unknown", report["status"])

    def test_wire_redirect_header_limit_unknown(self):
        raw = self.wire(302, headers=b"Location: " + b"x"*17000 + b"\r\n")
        report, _, _ = self.pipeline({(18080, "/api/auth/me"): raw})
        self.assertEqual("unknown", report["status"])
        self.assertIn(report["services"]["api"]["checks"]["endpoint"]["reason"],
                      ("RESPONSE_TOO_LARGE", "HTTP_INVALID"))

    def test_wire_redirect_total_limit_unknown(self):
        raw = self.wire(302, b"x"*(health.BODY_LIMIT+16385))
        report, _, _ = self.pipeline({(18080, "/api/auth/me"): raw})
        self.assertEqual("RESPONSE_TOO_LARGE", report["services"]["api"]["checks"]["endpoint"]["reason"])
        self.assertEqual("unknown", report["status"])

    def test_wire_redirect_compression_remains_unknown(self):
        raw = self.wire(302, headers=b"Content-Encoding: gzip\r\n")
        report, _, _ = self.pipeline({(18080, "/api/auth/me"): raw})
        self.assertEqual("HTTP_ENCODING_UNSUPPORTED",
                         report["services"]["api"]["checks"]["endpoint"]["reason"])
        self.assertEqual("unknown", report["status"])

    def test_wire_chunked_redirect_unhealthy(self):
        raw = b"HTTP/1.1 307 Temporary Redirect\r\nTransfer-Encoding: chunked\r\n\r\n1\r\nx\r\n0\r\n\r\n"
        report, _, _ = self.pipeline({(18080, "/api/auth/me"): raw})
        self.assertEqual("unhealthy", report["status"])

    def test_wire_optional_nlp_redirect_degraded(self):
        cfg = config(nlp_enabled=True, nlp_startup_grace_seconds=180)
        report, _, _ = self.pipeline(cfg=cfg, nlp=self.wire(308))
        self.assertEqual("unhealthy", report["services"]["nlp"]["status"])
        self.assertEqual(("degraded", 3), (report["status"], report["exit_code"]))

    def test_wire_proxy_redirect_degraded_not_web_failure(self):
        report, _, _ = self.pipeline({(18081, "/api/auth/me"): self.wire(301)})
        self.assertEqual("healthy", report["services"]["web"]["status"])
        self.assertEqual("unhealthy", report["connections"]["web_api"]["status"])
        self.assertEqual(("degraded", 3), (report["status"], report["exit_code"]))

    def test_wire_timeout_unknown(self):
        report, _, _ = self.pipeline(connect_error=TimeoutError("synthetic"))
        self.assertEqual(("unknown", 2), (report["status"], report["exit_code"]))


if __name__ == "__main__":
    unittest.main()

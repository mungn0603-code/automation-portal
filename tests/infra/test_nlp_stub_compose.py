"""Preparation checks only: Compose parsing, shell syntax and loopback fixture."""
import contextlib
import io
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import threading
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
import nlp_http_stub as stub
import nlp_stub_network_probe as probe
from test_nlp_compose_config import assert_bind_no_create, bind_creation_encoding


class FixtureProbeTests(unittest.TestCase):
    def setUp(self):
        self.token = secrets.token_urlsafe(24)
        self.server = stub.make_server(self.token)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.base = "http://127.0.0.1:" + str(self.server.server_port)

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)

    def test_contract_probe_against_loopback_stub(self):
        result = probe.run(self.base, self.token)
        self.assertEqual(result, {"spring_client": "NOT_TESTED", "real_models": "NOT_TESTED"})

    def test_probe_fails_on_incorrect_shared_token(self):
        with self.assertRaises(probe.ProbeError):
            probe.run(self.base, self.token + "wrong")

    def test_cli_rejects_other_endpoint_without_contacting_it(self):
        with patch.dict(os.environ, {"NLP_BASE_URL": "http://unexpected.invalid",
                                     "NLP_SERVICE_TOKEN": self.token}):
            with patch.object(probe, "run") as run, contextlib.redirect_stderr(io.StringIO()) as err:
                self.assertEqual(probe.main(), 1)
                run.assert_not_called()
                self.assertNotIn(self.token, err.getvalue())

    def test_probe_rejects_old_or_missing_common_evidence_fields(self):
        original=stub.reply
        def missing(payload,state=None):
            code,body=original(payload,state)
            if code==200 and "status" in body:body.pop("context_used",None)
            return code,body
        with patch.object(stub,"reply",side_effect=missing),self.assertRaises(probe.ProbeError):
            probe.run(self.base,self.token)

    def test_probe_rejects_old_doc_shape(self):
        original=stub.reply
        def legacy(payload,state=None):
            code,body=original(payload,state)
            if code==200 and isinstance(body.get("answer"),dict) and body["answer"]["type"]=="DOC":
                body["answer"]={"type":"DOC","passages":[]}
            return code,body
        with patch.object(stub,"reply",side_effect=legacy),self.assertRaises(probe.ProbeError):
            probe.run(self.base,self.token)


@unittest.skipUnless(shutil.which("docker"), "Docker CLI absent; static Compose checks unverified")
class StubComposeTests(unittest.TestCase):
    def parse(self, missing=None):
        env = {k: v for k, v in os.environ.items() if not k.startswith(
            ("COMPOSE_", "NLP_", "POSTGRES_", "SPRING_", "API_", "WEB_", "HF_"))}
        env.update(COMPOSE_DISABLE_ENV_FILE="1",
                   NLP_STUB_PYTHON_IMAGE="static-only-python:never-run",
                   NLP_STUB_API_IMAGE="static-only-api:never-run",
                   NLP_STUB_TEST_TOKEN="static-placeholder-not-a-real-token")
        if missing:
            env.pop(missing)
        command = ["docker", "compose", "--project-directory", str(ROOT),
                   "--project-name", "ax-nlp-stub-static-only", "--env-file",
                   "NUL" if os.name == "nt" else "/dev/null",
                   "-f", str(ROOT / "infra/compose/nlp-stub-test.yaml"),
                   "--profile", "nlp-stub-test", "config", "--format", "json"]
        result = subprocess.run(command, cwd=ROOT, env=env, capture_output=True,
                                text=True, encoding="utf-8", timeout=30)
        if missing:
            self.assertNotEqual(result.returncode, 0)
            return
        self.assertEqual(result.returncode, 0, "Compose parser failed; do not print expanded secret config")
        return json.loads(result.stdout)

    def test_standalone_isolation_and_images(self):
        config = self.parse()
        self.assertEqual(set(config["services"]), {"nlp", "api-probe", "contract-probe"})
        self.assertEqual(set(config["networks"]), {"stub"})
        self.assertTrue(config["networks"]["stub"]["internal"])
        self.assertNotIn("volumes", config)
        tokens = []
        allowed_sources = {
            "nlp": "tests/infra/nlp_http_stub.py",
            "api-probe": "tests/infra/nlp_stub_probe.sh",
            "contract-probe": "tests/infra/nlp_stub_network_probe.py",
        }
        for name, service in config["services"].items():
            self.assertFalse(service.get("ports"))
            self.assertFalse(service.get("build"))
            self.assertFalse(service.get("container_name"))
            self.assertFalse(service.get("network_mode"))
            self.assertEqual(service["pull_policy"], "never")
            self.assertEqual(service["profiles"], ["nlp-stub-test"])
            self.assertTrue(service["read_only"])
            self.assertEqual(set(service["networks"]), {"stub"})
            self.assertFalse(any(k.startswith(("POSTGRES_", "SPRING_DATASOURCE_", "HF_"))
                                 for k in service["environment"]))
            tokens.append(service["environment"]["NLP_SERVICE_TOKEN"])
            mounts = service["volumes"]
            self.assertEqual(len(mounts), 1)
            mount = mounts[0]
            self.assertEqual(mount["type"], "bind")
            self.assertTrue(mount["read_only"])
            assert_bind_no_create(self, mount, ROOT / "infra/compose/nlp-stub-test.yaml", name,
                                  bind_creation_encoding())
            self.assertEqual(Path(mount["source"]).resolve(), (ROOT / allowed_sources[name]).resolve())
        self.assertEqual(len(set(tokens)), 1)
        for name in ("api-probe", "contract-probe"):
            self.assertEqual(set(config["services"][name]["depends_on"]), {"nlp"})
            self.assertEqual(config["services"][name]["depends_on"]["nlp"]["condition"], "service_healthy")
        self.assertEqual(config["services"]["api-probe"]["entrypoint"],
                         ["bash", "/opt/tests/nlp_stub_probe.sh"])
        self.assertEqual(config["services"]["api-probe"]["environment"]["NLP_BASE_URL"], "http://nlp:8000")

    def test_each_required_variable_is_enforced(self):
        for name in ("NLP_STUB_PYTHON_IMAGE", "NLP_STUB_API_IMAGE", "NLP_STUB_TEST_TOKEN"):
            with self.subTest(name=name):
                self.parse(missing=name)

    def test_api_shell_syntax_only(self):
        git_bash = Path("C:/Program Files/Git/bin/bash.exe")
        bash = str(git_bash) if os.name == "nt" and git_bash.is_file() else shutil.which("bash")
        if not bash or (os.name == "nt" and "system32" in bash.lower()):
            self.skipTest("A local Bash parser is unavailable; do not launch WSL/containers automatically")
        result = subprocess.run([bash, "-n", str(ROOT / "tests/infra/nlp_stub_probe.sh")],
                                capture_output=True, timeout=10)
        self.assertEqual(result.returncode, 0, "Bash syntax failed; no network commands executed")


if __name__ == "__main__":
    unittest.main()

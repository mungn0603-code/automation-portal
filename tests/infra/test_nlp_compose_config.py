"""Compose parser-only checks. Never builds images or contacts the Docker engine."""
import functools
import re
import tempfile
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("cache_pins", ROOT / "infra/scripts/nlp_cache_init.py")
pins = importlib.util.module_from_spec(spec)
spec.loader.exec_module(pins)


def bind_creation_token(mount):
    """Preserve missing vs false vs true; do not infer a runtime default."""
    if mount.get("type") != "bind" or not isinstance(mount.get("bind"), dict):
        raise AssertionError("Expected explicit long-syntax bind options")
    options = mount["bind"]
    if "create_host_path" not in options:
        return ("omitted",)
    value = options["create_host_path"]
    if type(value) is not bool:
        raise AssertionError("create_host_path must be boolean")
    return ("explicit", value)


@functools.lru_cache(maxsize=1)
def bind_creation_encoding():
    """Calibrate this CLI using parser-only false/true controls, never Docker up.

    Compose v2.39.4 omits false; v5.1.3 omits true. Missing alone proves neither.
    Both controls must remain distinguishable before an omission can be accepted.
    """
    with tempfile.TemporaryDirectory(prefix="ax-compose-bind-config-") as tmp:
        path = Path(tmp) / "control.json"
        source = "C:/__AX_STATIC_ONLY__/absent" if os.name == "nt" else "/__AX_STATIC_ONLY__/absent"
        path.write_text(json.dumps({"services": {"control": {
            "image": "static-only:never-run", "volumes": [
                {"type": "bind", "source": source, "target": "/false", "bind": {"create_host_path": False}},
                {"type": "bind", "source": source, "target": "/true", "bind": {"create_host_path": True}}]}}}), encoding="utf-8")
        env = {k: v for k, v in os.environ.items() if not k.startswith("COMPOSE_")}
        env["COMPOSE_DISABLE_ENV_FILE"] = "1"
        result = subprocess.run(["docker", "compose", "--project-directory", tmp,
            "--project-name", "ax-bind-config-only", "--env-file", "NUL" if os.name == "nt" else "/dev/null",
            "-f", str(path), "config", "--format", "json"], env=env,
            capture_output=True, text=True, encoding="utf-8", timeout=30)
        if result.returncode:
            raise AssertionError("Compose bind control parser failed; expanded config is not logged")
        mounts = {m["target"]: m for m in json.loads(result.stdout)["services"]["control"]["volumes"]}
        false, true = (bind_creation_token(mounts[target]) for target in ("/false", "/true"))
        if (false == true or false not in (("omitted",), ("explicit", False))
                or true not in (("omitted",), ("explicit", True))):
            raise AssertionError("Compose cannot distinguish false/true bind controls")
        return false, true


def assert_bind_no_create(case, mount, source_file, service, encoding):
    """Check explicit source policy AND calibrated effective config; fail closed.

    This intentionally recognizes only the repository's long-syntax YAML layout.
    Unknown/short/duplicate declarations fail rather than assuming safe defaults.
    """
    source = Path(source_file).read_text(encoding="utf-8")
    services = re.findall(r"(?ms)^  " + re.escape(service) + r":\n(.*?)(?=^  [^ ]|^\S|\Z)", source)
    case.assertEqual(len(services), 1, "Expected a unique source service")
    blocks = re.findall(r"(?ms)^      - type: bind[ \t]*\n(.*?)(?=^      - |^    [^ ]|^\S|\Z)", services[0])
    blocks = [block for block in blocks if re.search(
        r"(?m)^        target: " + re.escape(mount["target"]) + r"[ \t]*$", block)]
    case.assertEqual(len(blocks), 1, "Expected a unique long-syntax source bind")
    case.assertRegex(blocks[0], r"(?m)^        bind:[ \t]*\n          create_host_path: false[ \t]*$",
                     "Source must explicitly disable host-path creation")
    false, true = encoding
    case.assertNotEqual(false, true, "Ambiguous Compose false/true controls")
    case.assertEqual(bind_creation_token(mount), false,
                     "Rendered bind differs from this CLI's explicit-false control")


class BindCreationCompatibilityTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.path = Path(self.tmp.name) / "source.yaml"
        self.source = ("services:\n  test:\n    volumes:\n      - type: bind\n"
                       "        source: /unused\n        target: /data\n        bind:\n"
                       "          create_host_path: false\n")
        self.path.write_text(self.source, encoding="utf-8")

    def check(self, options, encoding):
        assert_bind_no_create(self, {"type": "bind", "target": "/data", "bind": options},
                              self.path, "test", encoding)

    def test_legacy_omission_requires_false_control_not_default(self):
        self.check({}, (("omitted",), ("explicit", True)))
        with self.assertRaises(AssertionError):
            self.check({"create_host_path": True}, (("omitted",), ("explicit", True)))

    def test_modern_omission_means_true_and_is_rejected(self):
        self.check({"create_host_path": False}, (("explicit", False), ("omitted",)))
        with self.assertRaises(AssertionError):
            self.check({}, (("explicit", False), ("omitted",)))

    def test_source_missing_or_true_is_rejected_even_if_output_looks_false(self):
        for line in ("", "          create_host_path: true\n"):
            self.path.write_text(self.source.replace("          create_host_path: false\n", line), encoding="utf-8")
            with self.subTest(line=line), self.assertRaises(AssertionError):
                self.check({}, (("omitted",), ("explicit", True)))

    def test_ambiguous_control_or_non_boolean_output_is_rejected(self):
        with self.assertRaises(AssertionError):
            self.check({}, (("omitted",), ("omitted",)))
        for value in (0, None, "false"):
            with self.subTest(value=value), self.assertRaises(AssertionError):
                self.check({"create_host_path": value}, (("explicit", False), ("omitted",)))

    def test_short_or_duplicate_source_declarations_are_rejected(self):
        for source in ("services:\n  test:\n    volumes: [./unused:/data]\n",
                       self.source + self.source.split("    volumes:\n")[1]):
            self.path.write_text(source, encoding="utf-8")
            with self.subTest(source=source), self.assertRaises(AssertionError):
                self.check({}, (("omitted",), ("explicit", True)))


@unittest.skipUnless(shutil.which("docker"), "Docker CLI is not installed; static Compose tests unverified")
class ComposeTests(unittest.TestCase):
    def setUp(self):
        prefixes = ("COMPOSE_", "POSTGRES_", "SPRING_", "NLP_", "API_", "WEB_",
                    "AUTH_", "TEST_LOGIN_", "DOCUMENT_", "HF_", "EMBEDDING_", "ANSWER_",
                    "SPECIAL_DAY_", "DISCORD_", "SLACK_")
        self.env = {k: v for k, v in os.environ.items() if not k.startswith(prefixes)}
        prefix = "C:/__AX_STATIC_ONLY__" if os.name == "nt" else "/__AX_STATIC_ONLY__"
        self.env.update(
            COMPOSE_DISABLE_ENV_FILE="1", POSTGRES_DB="static_only", POSTGRES_USER="static_only",
            POSTGRES_PASSWORD="static-placeholder-not-a-real-password",
            POSTGRES_DATA_DIR=prefix + "/postgres", API_DOCUMENTS_HOST_DIR=prefix + "/api-documents", API_HOST_PORT="18080",
            AUTH_ALLOWED_ORIGINS="http://localhost:18081", NLP_IMAGE="static-parse-only:never-run",
            NLP_SERVICE_TOKEN="static-placeholder-not-a-real-token",
            NLP_MODELS_HOST_DIR=prefix + "/models", NLP_DATA_HOST_DIR=prefix + "/data",
            NLP_KB_HOST_DIR=prefix + "/kb", NLP_CACHE_INIT_HOST_DIR=prefix + "/new-init-cache",
            NLP_MEMORY_LIMIT="1g", NLP_CPU_LIMIT="1", NLP_HEALTH_START_PERIOD="60s")

    def parse(self, *, overlay=False, profile=False, ci=False, initializer=False, omit=()):
        command = ["docker", "compose", "--project-directory", str(ROOT),
                   "--project-name", "ax-nlp-static-only",
                   "--env-file", "NUL" if os.name == "nt" else "/dev/null"]
        if initializer:
            files = ["infra/compose/nlp-cache-init.yaml"]
        else:
            files = ["compose.yaml"]
            if ci:
                files.append("infra/compose/ci.yaml")
            files.append("infra/compose/application.yaml")
            if overlay:
                files.append("infra/compose/nlp.yaml")
        for file in files:
            command += ["-f", str(ROOT / file)]
        if profile:
            command += ["--profile", "nlp-cache-init" if initializer else "nlp"]
        command += ["config", "--format", "json"]
        env = self.env.copy()
        for name in omit:
            env.pop(name, None)
        try:
            result = subprocess.run(command, cwd=ROOT, env=env, capture_output=True,
                                    text=True, encoding="utf-8", timeout=30)
        except subprocess.TimeoutExpired:
            self.fail("Compose parser timed out; no container operations were attempted")
        if omit:
            self.assertNotEqual(result.returncode, 0, "Required-variable omission unexpectedly accepted")
            return
        # Do not include expanded config, passwords, URLs or raw stderr in test failures.
        self.assertEqual(result.returncode, 0, "Compose parser failed; use config --quiet with dummy values to diagnose")
        return json.loads(result.stdout)["services"]

    def test_external_integrations_are_optional_and_only_forwarded_to_api(self):
        keys = ("SPECIAL_DAY_API_KEY", "DISCORD_WEBHOOK_URL", "SLACK_WEBHOOK_URL")
        cases = (
            {},
            dict.fromkeys(keys, ""),
            {"SPECIAL_DAY_API_KEY": "synthetic-key-not-valid",
             "DISCORD_WEBHOOK_URL": "https://discord.invalid/demo-only"},
            {"SPECIAL_DAY_API_KEY": "synthetic-key-not-valid",
             "DISCORD_WEBHOOK_URL": "https://discord.invalid/demo-only",
             "SLACK_WEBHOOK_URL": "https://slack.invalid/production-only"},
        )
        for overlay in (False, True):
            baseline = self.parse(ci=True, overlay=overlay, profile=overlay)
            for index, supplied in enumerate(cases):
                with self.subTest(overlay=overlay, case=index):
                    for key in keys:
                        self.env.pop(key, None)
                    self.env.update(supplied)
                    rendered = self.parse(ci=True, overlay=overlay, profile=overlay)
                    for key in keys:
                        self.assertEqual(rendered["api"]["environment"][key], supplied.get(key, ""))
                    for service in rendered:
                        if service != "api":
                            self.assertEqual(rendered[service], baseline[service])
                            for key in keys:
                                self.assertNotIn(key, rendered[service].get("environment", {}))

    def test_overlay_preserves_baseline_and_internal_contract(self):
        for ci in (False, True):
            with self.subTest(ci=ci):
                before = self.parse(ci=ci)
                after = self.parse(overlay=True, profile=True, ci=ci)
                self.assertEqual(set(after), {"web", "api", "db", "nlp"})
                for name in ("db", "web"):
                    self.assertEqual(before[name], after[name])
                api = after["api"].copy()
                api["environment"] = api["environment"].copy()
                self.assertEqual(api["environment"].pop("NLP_BASE_URL"), "http://nlp:8000")
                self.assertEqual(api["environment"].pop("NLP_SERVICE_TOKEN"),
                                 after["nlp"]["environment"]["NLP_SERVICE_TOKEN"])
                for key in ('NLP_KNOWLEDGE_SYNC_ENABLED','DOCUMENT_INDEX_ENABLED'):
                    self.assertEqual(api['environment'][key],'true')
                    self.assertEqual(before['api']['environment'][key],'false')
                    api['environment'][key]=before['api']['environment'][key]
                self.assertEqual(api, before["api"])
                nlp = after["nlp"]
                self.assertFalse(nlp.get("ports"))
                self.assertFalse(nlp.get("build"))
                self.assertFalse(nlp.get("depends_on"))
                self.assertEqual(nlp["profiles"], ["nlp"])
                self.assertEqual(nlp["pull_policy"], "never")
                self.assertEqual(nlp["command"], ["python", "/opt/infra/nlp_cache_init.py", "serve"])
                self.assertIn("default", nlp["networks"])
                self.assertIn("default", after["api"]["networks"])
                for name, value in pins.ENVIRONMENT.items():
                    self.assertEqual(nlp["environment"][name], value)
                self.assertEqual(nlp["environment"]["HF_HOME"], "/models")
                self.assertEqual(nlp["environment"]["HF_HUB_OFFLINE"], "1")
                mounts = {v["target"]: v for v in nlp["volumes"]}
                self.assertEqual(set(mounts), {"/models", "/data", "/kb", "/opt/infra/nlp_cache_init.py",
                    "/opt/infra/nlp_source_integrity.py", "/opt/infra/nlp_source_manifest.json"})
                self.assertEqual(len({mounts[p]["source"] for p in ("/models", "/data", "/kb")}), 3)
                self.assertTrue(mounts["/kb"]["read_only"])
                self.assertTrue(mounts["/opt/infra/nlp_cache_init.py"]["read_only"])
                self.assertTrue(mounts["/opt/infra/nlp_source_integrity.py"]["read_only"])
                self.assertTrue(mounts["/opt/infra/nlp_source_manifest.json"]["read_only"])
                for mount in mounts.values():
                    assert_bind_no_create(self, mount, ROOT / "infra/compose/nlp.yaml", "nlp",
                                          bind_creation_encoding())

    def test_model_cache_read_only_toggle_preserves_other_services_and_mounts(self):
        baseline = self.parse(ci=True, overlay=True, profile=True)
        default_models = next(m for m in baseline["nlp"]["volumes"] if m["target"] == "/models")
        self.assertFalse(default_models.get("read_only", False))
        for value, expected in (("false", False), ("true", True)):
            with self.subTest(value=value):
                self.env["NLP_MODELS_READ_ONLY"] = value
                services = self.parse(ci=True, overlay=True, profile=True)
                for name in ("db", "api", "web"):
                    self.assertEqual(services[name], baseline[name])
                mounts = {m["target"]: m for m in services["nlp"]["volumes"]}
                self.assertIs(mounts["/models"].get("read_only", False), expected)
                self.assertFalse(mounts["/data"].get("read_only", False))
                self.assertTrue(mounts["/kb"]["read_only"])
                assert_bind_no_create(self, mounts["/models"], ROOT / "infra/compose/nlp.yaml",
                                      "nlp", bind_creation_encoding())
                # The switch must affect only the runtime model mount, not service env/limits.
                mounts["/models"].pop("read_only", None)
                normalized = json.loads(json.dumps(baseline))
                next(m for m in normalized["nlp"]["volumes"] if m["target"] == "/models").pop("read_only", None)
                self.assertEqual(services, normalized)
                init = self.parse(initializer=True, profile=True)["nlp-cache-init"]
                self.assertFalse(next(m for m in init["volumes"] if m["target"] == "/models").get("read_only", False))

    def test_model_cache_toggle_does_not_change_baseline_without_nlp(self):
        before = self.parse(ci=True)
        self.env["NLP_MODELS_READ_ONLY"] = "true"
        self.assertEqual(before, self.parse(ci=True))

    def test_long_running_services_restart_after_process_exit(self):
        base = self.parse(ci=True)
        self.assertEqual(set(base), {"db", "api", "web"})
        full = self.parse(ci=True, overlay=True, profile=True)
        self.assertEqual(set(full), {"db", "api", "web", "nlp"})
        for config in (base, full):
            for name, service in config.items():
                with self.subTest(service=name, full="nlp" in config):
                    self.assertEqual(service["restart"], "unless-stopped")
        # NLP remains optional; workers are not a hard prerequisite for API/web startup.
        self.assertNotIn("nlp", full["api"].get("depends_on", {}))

    def test_optional_profile_and_baseline(self):
        self.assertNotIn("nlp", self.parse(overlay=True))
        for name in list(self.env):
            if name.startswith("NLP_"):
                self.env.pop(name)
        self.assertEqual(set(self.parse()), {"api", "db", "web"})

    def test_missing_runtime_variables_are_rejected(self):
        for name in ("NLP_IMAGE", "NLP_SERVICE_TOKEN", "NLP_MODELS_HOST_DIR",
                     "NLP_DATA_HOST_DIR", "NLP_KB_HOST_DIR", "NLP_MEMORY_LIMIT",
                     "NLP_CPU_LIMIT", "NLP_HEALTH_START_PERIOD"):
            with self.subTest(name=name):
                self.parse(overlay=True, profile=True, omit=(name,))


    def test_pdf_persistence_and_worker_defaults(self):
        services=self.parse(ci=True)
        api=services['api']
        self.assertEqual(api['environment']['DOCUMENT_STORAGE_DIR'],'/data/documents')
        for key,value in {'NLP_CONNECT_TIMEOUT':'3s','NLP_READ_TIMEOUT':'10s',
                          'NLP_DOCUMENT_READ_TIMEOUT':'60s','NLP_KNOWLEDGE_READ_TIMEOUT':'30s'}.items():
            self.assertEqual(api['environment'][key],value)
        mount=next(v for v in api['volumes'] if v['target']=='/data/documents')
        self.assertEqual(mount['source'],self.env['API_DOCUMENTS_HOST_DIR'])
        self.assertFalse(mount.get('read_only',False))
        assert_bind_no_create(self, mount, ROOT / "infra/compose/application.yaml", "api",
                              bind_creation_encoding())
        self.assertNotEqual(mount['source'],self.env['POSTGRES_DATA_DIR'])
        self.assertNotEqual(mount['source'],self.env['NLP_DATA_HOST_DIR'])
        self.parse(omit=('API_DOCUMENTS_HOST_DIR',))

    def test_initializer_is_standalone_and_only_online_path(self):
        services = self.parse(initializer=True, profile=True)
        self.assertEqual(set(services), {"nlp-cache-init"})
        init = services["nlp-cache-init"]
        self.assertFalse(init.get("ports"))
        self.assertFalse(init.get("build"))
        self.assertFalse(init.get("depends_on"))
        self.assertEqual(init["environment"]["HF_HUB_OFFLINE"], "0")
        self.assertEqual(init["pull_policy"], "never")
        self.assertEqual(init["entrypoint"], ["python", "/opt/infra/nlp_cache_init.py"])
        self.assertEqual(init["command"], ["initialize"])
        mounts = {m["target"]: m for m in init["volumes"]}
        self.assertEqual(set(mounts), {"/models", "/opt/infra/nlp_cache_init.py"})
        self.assertNotEqual(mounts["/models"]["source"], self.env["POSTGRES_DATA_DIR"])
        self.assertTrue(mounts["/opt/infra/nlp_cache_init.py"]["read_only"])
        self.assertNotIn("NLP_SERVICE_TOKEN", init["environment"])
        for name in ("NLP_IMAGE", "NLP_CACHE_INIT_HOST_DIR"):
            self.parse(initializer=True, profile=True, omit=(name,))


class OfflineComposeTests(unittest.TestCase):
    """Text contract checks only: no Docker CLI/engine or YAML dependency required.

    These complement, not replace, the Compose parser tests above.
    """

    def test_mount_and_backup_paths_match_documentation(self):
        compose = (ROOT / 'infra/compose/nlp.yaml').read_text(encoding='utf-8')
        document = (ROOT / 'docs/deployment/nlp-compose-draft.md').read_text(encoding='utf-8')
        example = (ROOT / 'infra/compose/nlp.env.example').read_text(encoding='utf-8')
        for variable, target in [('NLP_MODELS_HOST_DIR', '/models'),
                                 ('NLP_DATA_HOST_DIR', '/data'), ('NLP_KB_HOST_DIR', '/kb')]:
            with self.subTest(target=target):
                self.assertIn('source: ${' + variable + ':?', compose)
                self.assertIn('target: ' + target + '\n', compose)
                self.assertIn(variable + '=', example)
                self.assertIn(target, document)
        kb_mount = compose.split('target: /kb\n', 1)[1].split('      - type:', 1)[0]
        self.assertIn('read_only: true', kb_mount)
        for path in ('/data/docs', '/data/kb', '/models', 'intent_definitions.yaml'):
            self.assertIn(path, document)
        # Definitions are optional. Never require/promote the draft or a deleted rules file.
        kb_dir = ROOT / "seed/dummy-pack" / "07_\ubb3c\uc5b4\ubcf4\uae30"
        self.assertTrue(kb_dir.is_dir())
        self.assertFalse((kb_dir / "intent_rules.yaml").exists())
        self.assertIn("optional", document)
        self.assertNotIn("intent_rules.yaml", document)
        self.assertIn('Back up /data/docs and /data/kb together', document)
        self.assertIn('Spring DB revision', document)
        self.assertIn('PostgreSQL pg_dump does not include these files', document)

    def test_runtime_model_and_offline_contract_stays_pinned(self):
        compose = (ROOT / 'infra/compose/nlp.yaml').read_text(encoding='utf-8')
        initializer = (ROOT / 'infra/compose/nlp-cache-init.yaml').read_text(encoding='utf-8')
        for key, value in pins.ENVIRONMENT.items():
            self.assertIn(key + ': ' + ('"' + value + '"' if key == 'EMBEDDING_PREFIX' else value), compose)
        self.assertIn('HF_HOME: /models', compose)
        self.assertIn('HF_HUB_OFFLINE: "1"', compose)
        self.assertIn('HF_HUB_OFFLINE: "0"', initializer)
        self.assertIn('NLP_SERVICE_TOKEN: ${NLP_SERVICE_TOKEN:?', compose)
        self.assertIn('NLP_KB_DIR: /kb', compose)
        self.assertIn('NLP_DATA_DIR: /data', compose)
        self.assertIn('pull_policy: never', compose)
        self.assertIn('profiles: [nlp]', compose)
        self.assertNotIn('ports:', compose)
        self.assertNotIn('depends_on:', compose)

    def test_worker_storage_and_timeout_keys_match_actual_spring(self):
        app=(ROOT/'apps/api/src/main/resources/application.yaml').read_text(encoding='utf-8')
        for expression in ('DOCUMENT_STORAGE_DIR:./data/documents','DOCUMENT_INDEX_ENABLED:true',
            'NLP_KNOWLEDGE_SYNC_ENABLED:true','NLP_CONNECT_TIMEOUT:3s','NLP_READ_TIMEOUT:10s',
            'NLP_DOCUMENT_READ_TIMEOUT:60s','NLP_KNOWLEDGE_READ_TIMEOUT:30s'):
            self.assertIn('${'+expression+'}',app)
        dockerfile=(ROOT/'apps/api/Dockerfile').read_text(encoding='utf-8')
        self.assertIn('USER 10001',dockerfile)
        for file in ('DocumentIndexConfig.java','NlpKnowledgeSyncConfig.java'):
            paths=list((ROOT/'apps/api/src/main/java').rglob(file));self.assertEqual(len(paths),1)
            config=paths[0].read_text(encoding='utf-8')
            self.assertIn('ConditionalOnProperty',config)
            self.assertIn('servlet',config)
        junit=(ROOT/'apps/api/src/test/resources/application.properties').read_text(encoding='utf-8')
        for key in ('portal.documents.index.enabled=false','portal.nlp.knowledge-sync.enabled=false',
                    'portal.nlp.retention-cleanup.enabled=false'):
            self.assertIn(key,junit)

    def test_content_only_policy_is_consistent_across_infra_documents(self):
        integrity = pins.source_integrity()
        integrity.verify_source(ROOT/"nlp", pins.SOURCE_MANIFEST)
        text = (ROOT/"docs/deployment/nlp-source-integrity.md").read_text(encoding="utf-8")
        for phrase in ("PR review", "NLP owner", "requirements.lock", "Dockerfile", "mismatch"):
            self.assertIn(phrase, text)
        self.assertNotIn("approval.state", (ROOT/"infra/scripts/nlp_cache_init.py").read_text())


if __name__ == "__main__":
    unittest.main()

class ExpansionSettingsTests(unittest.TestCase):
    """Evaluate only reviewed settings AST; never import NLP/model dependencies."""

    def settings(self, kb, overrides=None):
        import ast
        from unittest.mock import patch
        tree = ast.parse((ROOT / "nlp/app/main.py").read_text(encoding="utf-8"))
        names = {"_KB_EXPANSIONS", "ASK_EXPANSIONS_FILE", "ASK_THRESHOLD", "ASK_CLARIFY_THRESHOLD"}
        nodes = [n for n in tree.body
                 if (isinstance(n, ast.FunctionDef) and n.name == "ask_thresholds")
                 or (isinstance(n, ast.Assign) and any(
                     isinstance(x, ast.Name) and x.id in names
                     for t in n.targets for x in ast.walk(t)))]
        self.assertEqual(len(nodes), 4)
        ns = {"KB_DIR": kb, "os": os}
        with patch.dict(os.environ, overrides or {}, clear=True):
            exec(compile(ast.Module(body=nodes, type_ignores=[]), "reviewed-settings", "exec"), ns)
        return ns

    def test_csv_absent_disables_and_uses_original_thresholds(self):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            ns = self.settings(Path(tmp))
            self.assertEqual(ns["ASK_EXPANSIONS_FILE"], "")
            self.assertEqual((ns["ASK_THRESHOLD"], ns["ASK_CLARIFY_THRESHOLD"]), (0.64, 0.44))

    def test_csv_present_enables_and_uses_expansion_thresholds(self):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            kb = Path(tmp)
            (kb / "expected_questions.csv").write_bytes(b"evidence,question\nQA:qa1,example\n")
            ns = self.settings(kb)
            self.assertEqual(ns["ASK_EXPANSIONS_FILE"], str(kb / "expected_questions.csv"))
            self.assertEqual((ns["ASK_THRESHOLD"], ns["ASK_CLARIFY_THRESHOLD"]), (0.76, 0.52))

    def test_explicit_empty_disables_even_when_csv_exists(self):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            kb = Path(tmp)
            (kb / "expected_questions.csv").write_bytes(b"evidence,question\n")
            ns = self.settings(kb, {"ASK_EXPANSIONS_FILE": ""})
            self.assertEqual(ns["ASK_EXPANSIONS_FILE"], "")
            self.assertEqual((ns["ASK_THRESHOLD"], ns["ASK_CLARIFY_THRESHOLD"]), (0.64, 0.44))

    def test_explicit_path_is_selected_not_silently_fallback(self):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            path = str(Path(tmp) / "not-present.csv")
            ns = self.settings(Path(tmp), {"ASK_EXPANSIONS_FILE": path})
            self.assertEqual(ns["ASK_EXPANSIONS_FILE"], path)
            self.assertFalse(Path(path).exists())  # Selection is not readability/startup validation.
            self.assertEqual(ns["ASK_THRESHOLD"], 0.76)

    def test_explicit_threshold_overrides_still_win(self):
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            ns = self.settings(Path(tmp), {"ASK_CONFIDENCE_THRESHOLD": "0.81", "ASK_CLARIFY_THRESHOLD": "0.61"})
            self.assertEqual((ns["ASK_THRESHOLD"], ns["ASK_CLARIFY_THRESHOLD"]), (0.81, 0.61))

    def test_seed_csv_has_engine_columns_and_nonempty_questions(self):
        import csv
        path = ROOT / "seed/dummy-pack" / "07_물어보기" / "expected_questions.csv"
        with path.open(encoding="utf-8", newline="") as stream:
            reader = csv.DictReader(stream)
            self.assertEqual(reader.fieldnames, ["evidence", "question"])
            rows = list(reader)
        self.assertTrue(rows)
        for row in rows:
            self.assertTrue(row["evidence"].startswith(("QA:", "DOC:", "SCREEN:")))
            self.assertTrue(row["question"].strip())

    def test_overlay_preserves_auto_selection_and_existing_ro_mount(self):
        compose = (ROOT / "infra/compose/nlp.yaml").read_text(encoding="utf-8")
        self.assertNotIn("ASK_EXPANSIONS_FILE:", compose)
        self.assertNotIn("ASK_CONFIDENCE_THRESHOLD:", compose)
        self.assertNotIn("ASK_CLARIFY_THRESHOLD:", compose)
        kb_mount = compose.split("target: /kb\n", 1)[1].split("      - type:", 1)[0]
        self.assertIn("read_only: true", kb_mount)
        self.assertEqual(compose.count("target: /kb\n"), 1)

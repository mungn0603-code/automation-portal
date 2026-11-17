"""Offline unit tests: fake files/downloads only; no HF imports, models or Docker."""
import contextlib
import io
import importlib.util
import json
import os
import shutil
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[2] / "infra/scripts/nlp_cache_init.py"
spec = importlib.util.spec_from_file_location("nlp_cache_init", SCRIPT)
cache = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cache)


class CacheTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="ax-nlp-cache-unit-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.env = patch.dict(os.environ, {"HF_HUB_OFFLINE": "0"})
        self.env.start()
        self.addCleanup(self.env.stop)
        self.calls = []

    def fake_download(self, **kw):
        self.calls.append(kw)
        model = next(m for m in cache.MODELS if m["repo"] == kw["repo_id"])
        folder = cache.snapshot(self.root, model)
        folder.mkdir(parents=True)
        for name in kw["allow_patterns"]:
            target = folder / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text("fake-download-not-model-data:" + name, encoding="utf-8")
        return str(folder)

    def test_pinned_filtered_download_and_integrity(self):
        manifest = cache.initialize(self.root, self.fake_download)
        self.assertEqual(len(self.calls), 2)
        for call, model in zip(self.calls, cache.MODELS):
            self.assertEqual(call["revision"], model["revision"])
            self.assertEqual(call["allow_patterns"], list(model["files"]))
            self.assertFalse(call["token"])
            self.assertEqual(call["max_workers"], 1)
            self.assertEqual(Path(call["cache_dir"]), self.root / "hub")
            self.assertFalse(any(p.endswith(".bin") or p.startswith("onnx/") for p in call["allow_patterns"]))
        self.assertEqual(cache.verify_cache(self.root), manifest)

    def test_existing_directory_rejected_without_changes(self):
        file = self.root / "existing.txt"
        file.write_bytes(b"preserve")
        with self.assertRaises(ValueError):
            cache.initialize(self.root, self.fake_download)
        self.assertEqual(file.read_bytes(), b"preserve")
        self.assertFalse(self.calls)

    def test_reexecution_cannot_overwrite_completed_cache(self):
        cache.initialize(self.root, self.fake_download)
        before = (self.root / cache.MARKER).read_bytes()
        with self.assertRaises(ValueError):
            cache.initialize(self.root, self.fake_download)
        self.assertEqual(before, (self.root / cache.MARKER).read_bytes())
        self.assertEqual(len(self.calls), 2)

    def test_offline_initialization_is_rejected(self):
        with patch.dict(os.environ, {"HF_HUB_OFFLINE": "1"}):
            with self.assertRaises(ValueError):
                cache.initialize(self.root, self.fake_download)
        self.assertFalse(self.calls)

    def test_download_failure_never_marks_cache_complete(self):
        def fail(**kw):
            raise RuntimeError("synthetic network failure")
        with self.assertRaises(RuntimeError):
            cache.initialize(self.root, fail)
        self.assertFalse((self.root / cache.MARKER).exists())
        self.assertTrue((self.root / ".ax-nlp-cache-init-lock").is_dir())

    def test_corrupt_bytes_detected_even_when_size_unchanged(self):
        cache.initialize(self.root, self.fake_download)
        file = cache.snapshot(self.root, cache.MODELS[0]) / "model.safetensors"
        file.write_bytes(b"x" * file.stat().st_size)
        with self.assertRaises(ValueError):
            cache.verify_cache(self.root)

    def test_missing_file_or_wrong_revision_rejected(self):
        cache.initialize(self.root, self.fake_download)
        path = self.root / cache.MARKER
        manifest = json.loads(path.read_text(encoding="utf-8"))
        manifest["models"][0]["revision"] = "0" * 40
        path.write_text(json.dumps(manifest), encoding="utf-8")
        with self.assertRaises(ValueError):
            cache.verify_cache(self.root)

    def test_missing_marker_rejected(self):
        with self.assertRaises(FileNotFoundError):
            cache.verify_cache(self.root)

    def runtime_fixture(self):
        source = self.root / "source"
        shutil.copytree(SCRIPT.parents[2] / "nlp/app", source / "app")
        for name in ("requirements.lock",):
            shutil.copyfile(SCRIPT.parents[2] / "nlp" / name, source / name)
        integrity = cache.source_integrity()
        manifest = integrity.source_manifest(source)
        path = self.root / "unit-content.json"
        path.write_text(json.dumps(manifest), encoding="utf-8")
        return source, path

    def test_runtime_requires_matching_source_and_environment(self):
        source, manifest = self.runtime_fixture()
        values = dict(cache.ENVIRONMENT, HF_HOME="/models", HF_HUB_OFFLINE="1",
                      NLP_SERVICE_TOKEN="unit-only-placeholder")
        with patch.dict(os.environ, values, clear=True):
            cache.verify_runtime(source, manifest)
            for key, value in (("EMBEDDING_PREFIX", ""), ("HF_HUB_OFFLINE", "0"),
                               ("NLP_SERVICE_TOKEN", "")):
                with patch.dict(os.environ, {key: value}), self.assertRaises(ValueError):
                    cache.verify_runtime(source, manifest)
            (source / "app/main.py").write_text("# changed\n")
            with self.assertRaises(ValueError):
                cache.verify_runtime(source, manifest)

    def test_shipped_content_and_model_pins_are_explicit(self):
        integrity = cache.source_integrity()
        before = cache.SOURCE_MANIFEST.read_bytes()
        integrity.verify_source(SCRIPT.parents[2] / "nlp", cache.SOURCE_MANIFEST)
        self.assertEqual(before, cache.SOURCE_MANIFEST.read_bytes())
        self.assertEqual([(m["repo"], m["revision"]) for m in cache.MODELS], [
            ("dragonkue/multilingual-e5-small-ko-v2", "fcfc26bf355882620c48df58be112275bd756f50"),
            ("cross-encoder/mmarco-mMiniLMv2-L12-H384-v1", "1427fd652930e4ba29e8149678df786c240d8825")])
        self.assertEqual(cache.ENVIRONMENT["EMBEDDING_PREFIX"], "query: ")

    def test_complete_sources_allow_lf_crlf_and_refuse_each_tamper(self):
        source, manifest = self.runtime_fixture()
        values = dict(cache.ENVIRONMENT, HF_HOME="/models", HF_HUB_OFFLINE="1",
                      NLP_SERVICE_TOKEN="unit-only-placeholder")
        integrity = cache.source_integrity()
        files = [source / row["path"] for row in integrity.inventory(source)]
        with patch.dict(os.environ, values, clear=True):
            for ending in (b"\n", b"\r\n"):
                for file in files:
                    file.write_bytes(file.read_bytes().replace(b"\r\n", b"\n").replace(b"\n", ending))
                cache.verify_runtime(source, manifest)
            for file in files:
                original = file.read_bytes()
                file.write_bytes(original + b"\n# tampered\n")
                with self.subTest(file=file.name), self.assertRaisesRegex(ValueError, "content differs"):
                    cache.verify_runtime(source, manifest)
                file.write_bytes(original)
        self.assertFalse(self.calls)

    def test_runtime_rejects_changed_model_offline_or_missing_token(self):
        source, manifest = self.runtime_fixture()
        values = dict(cache.ENVIRONMENT, HF_HOME="/models", HF_HUB_OFFLINE="1",
                      NLP_SERVICE_TOKEN="unit-only-placeholder")
        with patch.dict(os.environ, values, clear=True):
            cache.verify_runtime(source, manifest)
            for key, value in [("EMBEDDING_REVISION", "0"*40), ("ANSWER_RERANKER_REVISION", "0"*40),
                               ("EMBEDDING_MODEL", "unapproved/model"), ("ANSWER_RERANKER", "unapproved/reranker"),
                               ("HF_HOME", "/different"), ("HF_HUB_OFFLINE", "0"), ("NLP_SERVICE_TOKEN", "")]:
                with self.subTest(key=key), patch.dict(os.environ, {key:value}), self.assertRaises(ValueError):
                    cache.verify_runtime(source, manifest)
            del os.environ["NLP_SERVICE_TOKEN"]
            with self.assertRaises(ValueError):
                cache.verify_runtime(source, manifest)

    def test_serve_allows_match_without_approval_but_refuses_changed_source(self):
        source, manifest = self.runtime_fixture()
        original_verify = cache.verify_runtime
        values = dict(cache.ENVIRONMENT, HF_HOME="/models", HF_HUB_OFFLINE="1",
                      NLP_SERVICE_TOKEN="unit-only-placeholder")
        for tamper in (False, True):
            if tamper:(source/"app/main.py").write_bytes(b"# tamper\n")
            with self.subTest(tamper=tamper),patch.dict(os.environ,values,clear=True), \
                    patch("sys.argv",["cache","serve"]), \
                    patch.object(cache,"verify_runtime",side_effect=lambda: original_verify(source,manifest)), \
                    patch.object(cache,"verify_cache") as check,patch.object(cache.os,"execvp") as execute, \
                    contextlib.redirect_stderr(io.StringIO()),contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(cache.main(),1 if tamper else 0)
                self.assertEqual(check.call_count,0 if tamper else 1)
                self.assertEqual(execute.call_count,0 if tamper else 1)


if __name__ == "__main__":
    unittest.main()

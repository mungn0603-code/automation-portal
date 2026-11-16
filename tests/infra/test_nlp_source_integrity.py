"""Full NLP source integrity tests. Temporary content manifests only; no application/model imports."""
import ast
import contextlib
import copy
import importlib.util
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("source_integrity_tests",
    ROOT / "infra/scripts/nlp_source_integrity.py")
guard = importlib.util.module_from_spec(spec)
spec.loader.exec_module(guard)

class IntegrityTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="ax-nlp-source-unit-")
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name) / "source"
        (self.root / "app/nested").mkdir(parents=True)
        for name in ("app/__init__.py", "app/main.py", "app/engine.py",
                     "app/kb.py", "app/nested/more.py", "requirements.lock", "requirements.txt", "Dockerfile"):
            (self.root / name).write_bytes(b"# fixture\n")
        self.manifest = guard.source_manifest(self.root, "1" * 40)
        self.path = Path(self.tmp.name) / "manifest.json"
        self.write_manifest()
    def write_manifest(self, manifest=None):
        self.path.write_text(json.dumps(manifest or self.manifest), encoding="utf-8")
    def verify(self):
        return guard.verify_source(self.root,self.path)
    def test_complete_set_and_deterministic_sorted_digest(self):
        self.assertEqual(self.verify()["files"],6)
        again=guard.source_manifest(self.root,"1"*40)
        self.assertEqual(self.manifest,again)
        self.assertEqual([x["path"] for x in again["files"]],
                         sorted(x["path"] for x in again["files"]))
    def test_lock_scope_matches_original_image_without_requiring_txt(self):
        self.assertEqual(guard.SCOPE, {"python_root": "app", "extra_files": ["requirements.lock"]})
        names = [row["path"] for row in self.manifest["files"]]
        self.assertIn("requirements.lock", names)
        self.assertNotIn("requirements.txt", names)
        (self.root/"requirements.txt").unlink()
        self.verify()
        (self.root/"requirements.txt").write_bytes(b"# development input only\n")
        self.verify()
        dockerfile=(ROOT/"nlp/Dockerfile").read_text(encoding="utf-8")
        self.assertIn("COPY requirements.lock .", dockerfile)
        self.assertIn("-r requirements.lock", dockerfile)
        self.assertNotIn("COPY requirements.txt", dockerfile)

    def test_txt_cannot_substitute_for_missing_or_tampered_lock(self):
        lock=self.root/"requirements.lock"
        original=lock.read_bytes()
        lock.write_bytes(original+b"# changed\n")
        with self.assertRaisesRegex(ValueError,"content differs"):
            self.verify()
        lock.unlink()
        (self.root/"requirements.txt").write_bytes(original)
        with self.assertRaisesRegex(ValueError,"Required source artifact.*requirements.lock"):
            self.verify()

    def test_added_python_file_including_nested_refused(self):
        for name in ("app/unapproved.py","app/nested/new.py"):
            p=self.root/name;p.write_text("# new")
            with self.subTest(path=name),self.assertRaisesRegex(ValueError,"file set"):
                self.verify()
            p.unlink()
    def test_each_missing_file_refused(self):
        for row in self.manifest["files"]:
            p=self.root/row["path"];raw=p.read_bytes();p.unlink()
            with self.subTest(path=row["path"]),self.assertRaises(ValueError):
                self.verify()
            p.write_bytes(raw)
    def test_each_content_tamper_including_kb_requirements_refused(self):
        for row in self.manifest["files"]:
            p=self.root/row["path"];raw=p.read_bytes();p.write_bytes(raw+b"# changed")
            with self.subTest(path=row["path"]),self.assertRaisesRegex(ValueError,"content differs"):
                self.verify()
            p.write_bytes(raw)
    def test_lf_crlf_equal_but_other_whitespace_changes_refused(self):
        for row in self.manifest["files"]:
            p=self.root/row["path"];p.write_bytes(p.read_bytes().replace(b"\n",b"\r\n"))
        self.verify()
        (self.root/"app/main.py").write_bytes(b"# fixture \r\n")
        with self.assertRaises(ValueError):self.verify()
    def test_lone_cr_bom_and_invalid_utf8_refused(self):
        p=self.root/"app/main.py"
        for raw in (b"# fixture\r",b"\xef\xbb\xbf# fixture\n",b"\xff"):
            p.write_bytes(raw)
            with self.subTest(raw=raw),self.assertRaises((ValueError,UnicodeDecodeError)):
                self.verify()
    def test_approval_metadata_not_required_or_used_and_no_auto_refresh(self):
        for approval in (None, {"state":"candidate","approved_by":None,"reference":None},
                         {"state":"approved"}, {"state":"other"}):
            value=copy.deepcopy(self.manifest)
            if approval is not None:value["approval"]=approval
            self.write_manifest(value);before=self.path.read_bytes()
            self.verify()
            self.assertEqual(before,self.path.read_bytes())
        self.assertNotIn("approval",guard.source_manifest(self.root))

    def test_source_commit_is_optional_provenance_not_authorization(self):
        value=guard.source_manifest(self.root)
        self.assertNotIn("source_commit",value)
        self.write_manifest(value);self.verify()
        value["source_commit"]="historical reference only"
        self.write_manifest(value);self.verify()

    def test_schema_requires_exact_integer_one(self):
        self.assertEqual(guard.validate_manifest(self.manifest), self.manifest["files"])
        for schema in (True, False, 1.0, "1", None, 0, 2):
            value = copy.deepcopy(self.manifest)
            value["schema"] = schema
            with self.subTest(schema=schema, value_type=type(schema).__name__), \
                    self.assertRaisesRegex(ValueError, "^Unsupported source manifest policy$"):
                guard.validate_manifest(value)
        value = copy.deepcopy(self.manifest)
        del value["schema"]
        with self.assertRaisesRegex(ValueError, "^Unsupported source manifest policy$"):
            guard.validate_manifest(value)

    def test_malformed_manifest_is_refused(self):
        for value in (None, [], {}, {**self.manifest,"schema":2},
                      {**self.manifest,"files":[]}, {**self.manifest,"bundle_sha256":"0"*64}):
            with self.subTest(value=value),self.assertRaises(ValueError):
                guard.compare_source_content(self.root,value)

    def test_manifest_unsorted_duplicate_or_path_escape_refused(self):
        for mode in ("reverse","duplicate","escape","digest","scope"):
            value=copy.deepcopy(self.manifest)
            if mode=="reverse":value["files"].reverse()
            if mode=="duplicate":value["files"].append(value["files"][0])
            if mode=="escape":value["files"][0]["path"]="../escape.py"
            if mode=="digest":value["bundle_sha256"]="0"*64
            if mode=="scope":value["scope"]={"python_root":"other"}
            with self.subTest(mode=mode),self.assertRaises(ValueError):
                guard.compare_source_content(self.root,value)
    def test_symlink_cannot_hide_or_substitute_sources(self):
        p=self.root/"app/linked.py"
        try:p.symlink_to(self.root/"app/main.py")
        except (OSError,NotImplementedError):
            self.skipTest("Host cannot create synthetic symlink")
        with self.assertRaisesRegex(ValueError,"symlink"):self.verify()
    def test_shipped_manifest_matches_checked_out_source(self):
        path=ROOT/"infra/scripts/nlp_source_manifest.json"
        before=path.read_bytes()
        self.assertEqual(guard.verify_source(ROOT/"nlp",path)["files"],len(guard.inventory(ROOT/"nlp")))
        self.assertEqual(before,path.read_bytes())

    def cli_check(self):
        output = io.StringIO()
        args = ["integrity", "check-candidate", "--source-root", str(self.root), "--manifest", str(self.path)]
        with patch("sys.argv", args), contextlib.redirect_stdout(output):
            code = guard.main()
        return code, output.getvalue()

    def test_cli_content_mismatch_names_relative_file_without_content_or_absolute_path(self):
        secret = "fixture-private-content"
        (self.root / "app/main.py").write_text(secret, encoding="utf-8")
        before = self.path.read_bytes()
        code, output = self.cli_check()
        self.assertEqual(code, 1)
        self.assertIn('NLP source content differs from reviewed manifest: "app/main.py"', output)
        self.assertNotIn(secret, output)
        self.assertNotIn(str(self.root), output)
        self.assertEqual(before, self.path.read_bytes())

    def test_cli_inventory_mismatch_lists_missing_and_added_files(self):
        (self.root / "app/engine.py").unlink()
        (self.root / "app/new.py").write_bytes(b"# fixture\n")
        code, output = self.cli_check()
        self.assertEqual(code, 1)
        self.assertIn('missing: ["app/engine.py"]', output)
        self.assertIn('added: ["app/new.py"]', output)
        self.assertNotIn(str(self.root), output)

    def test_cli_preserves_existing_valueerror_policy_message(self):
        self.manifest["schema"] = True
        self.write_manifest()
        code, output = self.cli_check()
        self.assertEqual(code, 1)
        self.assertIn("Unsupported source manifest policy", output)
        self.assertTrue(issubclass(guard.IntegrityError, ValueError))

    def test_cli_json_error_reports_location_not_manifest_data(self):
        self.path.write_text('{"private-token-field": }', encoding="utf-8")
        code, output = self.cli_check()
        self.assertEqual(code, 1)
        self.assertIn("Invalid manifest JSON: Expecting value", output)
        self.assertIn("line 1, column", output)
        self.assertNotIn("private-token-field", output)
        self.assertNotIn(str(self.path), output)

    def test_cli_encoding_error_reports_relative_source_only(self):
        (self.root / "app/main.py").write_bytes(b"secret-before-invalid-byte\xff")
        code, output = self.cli_check()
        self.assertEqual(code, 1)
        self.assertIn('Source file is not valid UTF-8: "app/main.py"', output)
        self.assertNotIn("secret-before", output)
        self.assertNotIn(str(self.root), output)

    def test_cli_untrusted_exception_text_is_never_printed(self):
        for error in (PermissionError("/private/absolute/secret-token"),
                      ValueError("/private/absolute/secret-token"),
                      RuntimeError("/private/absolute/secret-token")):
            with self.subTest(error=type(error).__name__), patch.object(guard, "verify_source", side_effect=error):
                code, output = self.cli_check()
            self.assertEqual(code, 1)
            self.assertIn(type(error).__name__, output)
            self.assertNotIn("/private", output)
            self.assertNotIn("secret-token", output)

    def test_cli_sensitive_environment_values_in_relative_filenames_are_redacted(self):
        secret = "fixture-service-secret"
        (self.root / ("app/" + secret + ".py")).write_bytes(b"# fixture\n")
        with patch.dict(os.environ, {"NLP_SERVICE_TOKEN": secret, "DB_PASSWORD": "fixture-password"}):
            code, output = self.cli_check()
        self.assertEqual(code, 1)
        self.assertIn("[REDACTED]", output)
        self.assertNotIn(secret, output)
        self.assertNotIn("fixture-password", output)

    def test_manual_generator_cannot_overwrite(self):
        before=self.path.read_bytes()
        args=["integrity","candidate","--source-root",str(self.root),
              "--source-commit","1"*40,"--output",str(self.path)]
        with patch("sys.argv",args),contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(guard.main(),1)
        self.assertEqual(before,self.path.read_bytes())
    def test_runtime_integrity_mismatch_stops_before_cache_or_uvicorn(self):
        spec=importlib.util.spec_from_file_location("runtime_gate_test",ROOT/"infra/scripts/nlp_cache_init.py")
        cache=importlib.util.module_from_spec(spec);spec.loader.exec_module(cache)
        (self.root/"app/main.py").write_bytes(b"# changed\n")
        with patch("sys.argv",["cache","serve"]), \
                patch.object(cache,"verify_runtime",side_effect=lambda: guard.verify_source(self.root,self.path)), \
                patch.object(cache,"verify_cache") as check,patch.object(cache.os,"execvp") as execute, \
                contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(cache.main(),1)
            check.assert_not_called();execute.assert_not_called()

    def test_unhashed_definition_and_data_are_not_treated_as_python_source(self):
        (self.root/"app/readme.txt").write_text("non-source")
        (self.root/"kb").mkdir()
        (self.root/"kb/intent_definitions.yaml").write_text("intents: []")
        self.verify()
    def test_optional_definition_selection_matches_latest_app_without_imports(self):
        # Evaluate only the two path-selection assignments, never import FastAPI/models.
        tree=ast.parse((ROOT/"nlp/app/main.py").read_text(encoding="utf-8"))
        wanted={"_KB_RULES","ASK_RULES_FILE"}
        nodes=[n for n in tree.body if isinstance(n,ast.Assign)
               and any(isinstance(t,ast.Name) and t.id in wanted for t in n.targets)]
        self.assertEqual(len(nodes),2)
        program=compile(ast.Module(body=nodes,type_ignores=[]),"optional-definitions","exec")
        kb=Path(self.tmp.name)/"kb";kb.mkdir()
        with patch.dict(os.environ,{},clear=True):
            ns={"KB_DIR":kb,"os":os};exec(program,ns)
            self.assertEqual(ns["ASK_RULES_FILE"],"")
            (kb/"intent_definitions.yaml").write_text("intents: []")
            ns={"KB_DIR":kb,"os":os};exec(program,ns)
            self.assertEqual(ns["ASK_RULES_FILE"],str(kb/"intent_definitions.yaml"))
            os.environ["ASK_RULES_FILE"]=""
            ns={"KB_DIR":kb,"os":os};exec(program,ns)
            self.assertEqual(ns["ASK_RULES_FILE"],"")
    def test_unreadable_directory_enumeration_fails_closed(self):
        def walk(*args, **kwargs):
            kwargs["onerror"](PermissionError("fixture"))
            return iter(())
        with patch.object(guard.os, "walk", side_effect=walk), self.assertRaisesRegex(ValueError, "enumerate"):
            self.verify()
    def test_dockerfile_is_outside_runtime_scope_and_original_image_is_used(self):
        self.assertNotIn("Dockerfile", [row["path"] for row in self.manifest["files"]])
        (self.root/"Dockerfile").write_bytes(b"# independent image build policy\n")
        self.verify()
        (self.root/"Dockerfile").unlink()
        self.verify()
        self.assertFalse((ROOT/"infra/docker/nlp-integrity.Dockerfile").exists())
        self.assertFalse((ROOT/"infra/docker/nlp-integrity.Dockerfile.dockerignore").exists())
        self.assertIn("REVIEWED_LOCAL_NLP_IMAGE",
                      (ROOT/"infra/compose/nlp.env.example").read_text(encoding="utf-8"))

if __name__=="__main__":
    unittest.main()

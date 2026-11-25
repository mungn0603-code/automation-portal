"""Synthetic offline tests. No scanner, package manager, Docker or network calls."""
import copy
import importlib.util
import json
import ast
import re
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("dependency_security", ROOT / "ops/dependency_security.py")
audit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(audit)
SOURCE = "a" * 40


def prepared(service="web"):
    p = audit.package("demo", "1.0.0", {"web": "npm", "nlp": "PyPI", "backend": "Maven"}[service],
                      "direct", development=False)
    scan = {"results": [{"packages": [{"package": {k: p[k] for k in ("ecosystem", "name", "version")}}]}]}
    return {"schema": 1, "service": service, "source_commit": SOURCE,
            "inputs": {x: "b" * 64 for x in audit.FILES[service]}, "tool": audit.TOOL,
            "scope": "partial" if service == "nlp" else "inventory",
            "limitations": ["Synthetic inventory only."], "packages": [p], "scan_input": scan,
            "scan_input_sha256": audit.digest(audit.canonical(scan)), "provenance": {}}


def raw_result(p, vulns=None):
    row = copy.deepcopy(p["scan_input"]["results"][0]["packages"][0])
    row["vulnerabilities"] = vulns or []
    return audit.canonical({"results": [{"source": {"path": "/private/hidden"},
                                        "packages": [row]}]})


def receipt(p, raw, code=0):
    return {"outcome": "completed", "source_commit": SOURCE,
            "prepared_sha256": audit.digest(audit.canonical(p)), "raw_sha256": audit.digest(raw),
            "tool_version": "2.7.1", "started_at": "2026-01-01T00:00:00Z",
            "ended_at": "2026-01-01T00:01:00Z", "exit_code": code}

def assert_web_inventory(case, root, rows):
    """Independent raw lockfile oracle; never uses production transformation helpers."""
    lock = json.loads((Path(root) / "apps/web/package-lock.json").read_text(encoding="utf-8"))
    expected = {path: item for path, item in lock["packages"].items() if path != ""}
    paths = [row["lock_path"] for row in rows]
    case.assertEqual(set(paths), set(expected))
    case.assertEqual(len(paths), len(set(paths)), "duplicate lock_path")
    case.assertEqual(len(rows), len(expected))
    case.assertNotIn("", paths)
    # Read identity directly from lock records, retaining alias names and every occurrence.
    expected_coordinates = {
        path: ("npm", item.get("name", path.rsplit("node_modules/", 1)[-1]), item["version"])
        for path, item in expected.items()
    }
    actual_coordinates = {
        row["lock_path"]: (row["ecosystem"], row["name"], row["version"]) for row in rows
    }
    case.assertEqual(actual_coordinates, expected_coordinates)
    case.assertEqual(len(set(actual_coordinates.values())), len(set(expected_coordinates.values())))


class ResultsTest(unittest.TestCase):
    def normalize(self, vulns=None, service="web"):
        p = prepared(service)
        raw = raw_result(p, vulns)
        return audit.normalize(p, raw, receipt(p, raw, 1 if vulns else 0))

    def test_clean(self):
        r = self.normalize()
        self.assertEqual(r["status"], "partial")
        self.assertEqual(r["finding_status"], "none_reported")
        self.assertEqual(r["coverage_status"], "query_unverified")
        self.assertFalse(r["provenance_verified"])
        self.assertEqual(r["vulnerability_groups"], 0)
        self.assertFalse(r["license_review_complete"])

    def test_single(self):
        r = self.normalize([{"id": "GHSA-demo"}])
        self.assertEqual(r["status"], "partial")
        self.assertEqual(r["finding_status"], "found")
        self.assertEqual(r["vulnerability_groups"], 1)

    def test_multiple(self):
        self.assertEqual(self.normalize([{"id": "A"}, {"id": "B"}])["vulnerability_groups"], 2)

    def test_alias_overlap(self):
        self.assertEqual(self.normalize([{"id": "A", "aliases": ["CVE-1"]},
                                         {"id": "B", "aliases": ["CVE-1"]}])["vulnerability_groups"], 1)

    def test_alias_bridge(self):
        self.assertEqual(self.normalize([{"id": "A"}, {"id": "B"},
                                         {"id": "C", "aliases": ["A", "B"]}])["vulnerability_groups"], 1)

    def test_no_unproven_merge(self):
        r = self.normalize([{"id": "A", "summary": "same"}, {"id": "B", "summary": "same"}])
        self.assertEqual(r["vulnerability_groups"], 2)

    def test_unknown_severity(self):
        v = self.normalize([{"id": "A"}])["findings"][0]["advisories"][0]
        self.assertEqual(v["severity"], [])
        self.assertEqual(v["severity_label"], "unknown")

    def test_unknown_fix(self):
        self.assertEqual(self.normalize([{"id": "A"}])["findings"][0]["advisories"][0]["fixed_versions"], [])

    def test_fix_scoped_to_package(self):
        vul = {"id": "A", "affected": [
            {"package": {"name": "other", "ecosystem": "npm"},
             "ranges": [{"type": "SEMVER", "events": [{"fixed": "9.0.0"}]}]},
            {"package": {"name": "demo", "ecosystem": "npm"},
             "ranges": [{"type": "SEMVER", "events": [{"fixed": "2.0.0"}]}]}]}
        v = self.normalize([vul])["findings"][0]["advisories"][0]
        self.assertEqual(v["fixed_versions"], ["2.0.0"])
        self.assertEqual(v["fix_selection"], "unverified")

    def test_relation_preserved(self):
        p = prepared()
        p["packages"][0]["relation"] = "transitive"
        raw = raw_result(p, [{"id": "A"}])
        r = audit.normalize(p, raw, receipt(p, raw, 1))
        self.assertEqual(r["findings"][0]["occurrences"][0]["relation"], "transitive")

    def test_partial_not_clean(self):
        r = self.normalize(service="nlp")
        self.assertEqual(r["status"], "partial")
        self.assertEqual(audit.exit_code(r), 2)

    def test_findings_reporting_exit(self):
        self.assertEqual(audit.exit_code(self.normalize([{"id": "A"}])), 2)
        self.assertEqual(audit.exit_code(audit.result_status("findings")), 0)

    def test_error_outcomes(self):
        p = prepared()
        for state in sorted(audit.ERRORS):
            with self.subTest(state=state):
                r = audit.normalize(p, b"", {"outcome": state, "exit_code": None})
                self.assertEqual(r["status"], state)
                self.assertEqual(audit.exit_code(r), 2)

    def test_tool_exit_127(self):
        p = prepared()
        raw = b""
        r = audit.normalize(p, raw, receipt(p, raw, 127))
        self.assertEqual(r["status"], "tool_failed")

    def test_no_packages_exit_128(self):
        p = prepared()
        r = audit.normalize(p, b"", receipt(p, b"", 128))
        self.assertEqual(r["status"], "input_missing")

    def test_unrecognized_exit(self):
        p = prepared()
        r = audit.normalize(p, b"", receipt(p, b"", 2))
        self.assertEqual(r["status"], "tool_failed")

    def test_malformed_json(self):
        p = prepared()
        with self.assertRaises(audit.InputError):
            audit.normalize(p, b"{", receipt(p, b"{"))

    def test_missing_results(self):
        p = prepared()
        raw = b"{}"
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, receipt(p, raw))

    def test_scope_missing_package(self):
        p = prepared()
        raw = b'{"results":[]}'
        with self.assertRaisesRegex(audit.InputError, "SCOPE_INCOMPLETE"):
            audit.normalize(p, raw, receipt(p, raw))

    def test_scope_extra_package(self):
        p = prepared()
        raw = raw_result(p).replace(b"demo", b"other")
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, receipt(p, raw))

    def test_exit_result_mismatch(self):
        p = prepared()
        raw = raw_result(p)
        with self.assertRaisesRegex(audit.InputError, "EXIT_RESULT"):
            audit.normalize(p, raw, receipt(p, raw, 1))

    def test_source_mismatch(self):
        p = prepared()
        raw = raw_result(p)
        r = receipt(p, raw)
        r["source_commit"] = "c" * 40
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, r)

    def test_prepared_hash_mismatch(self):
        p = prepared()
        raw = raw_result(p)
        r = receipt(p, raw)
        r["prepared_sha256"] = "c" * 64
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, r)

    def test_raw_hash_mismatch(self):
        p = prepared()
        raw = raw_result(p)
        r = receipt(p, raw)
        r["raw_sha256"] = "c" * 64
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, r)

    def test_version_mismatch(self):
        p = prepared()
        raw = raw_result(p)
        r = receipt(p, raw)
        r["tool_version"] = "unknown"
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, r)

    def test_unknown_scope(self):
        p = prepared()
        p["scope"] = "unknown"
        with self.assertRaises(audit.InputError):
            audit.normalize(p, b"", {"outcome": "not_run"})

    def test_duplicate_json_keys(self):
        with self.assertRaises(audit.InputError):
            audit.loads(b'{"x":1,"x":2}')

    def test_no_secret_echo(self):
        p = prepared()
        raw = raw_result(p, [{"id": "A", "summary": "TOKEN-SECRET /home/private"}])
        value = json.loads(raw)
        value["results"][0]["packages"][0]["package"]["private"] = "TOKEN-SECRET"
        raw = audit.canonical(value)
        text = audit.canonical(audit.normalize(p, raw, receipt(p, raw, 1))).decode()
        self.assertNotIn("TOKEN-SECRET", text)
        self.assertNotIn("/home/", text)
        self.assertNotIn("/private/", text)

    def test_bad_id_rejected_without_echo(self):
        with self.assertRaises(audit.InputError) as exc:
            self.normalize([{"id": "secret=https://example.invalid"}])
        self.assertNotIn("secret", str(exc.exception))

    def test_path_in_prepared_rejected(self):
        p = prepared()
        p["limitations"] = ["/home/private"]
        with self.assertRaises(audit.InputError):
            audit.normalize(p, b"", {"outcome": "not_run"})

    def test_cli_parse_failure_saved(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            p = prepared()
            raw = b"{"
            for name, data in [("p", audit.canonical(p)), ("r", raw),
                               ("receipt", audit.canonical(receipt(p, raw)))]:
                (root / name).write_bytes(data)
            code = audit.main(["normalize", "--prepared", str(root / "p"),
                               "--raw", str(root / "r"), "--receipt", str(root / "receipt"),
                               "--output", str(root / "result")])
            self.assertEqual(code, 2)
            self.assertEqual(json.loads((root / "result").read_text())["status"], "parse_failed")

    def test_no_overwrite(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "evidence"
            path.write_bytes(b"original")
            with self.assertRaises(FileExistsError):
                audit.write_new(path, {})
            self.assertEqual(path.read_bytes(), b"original")


class InputsTest(unittest.TestCase):
    def test_missing_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(audit.InputError):
                audit.read_file(Path(tmp) / "missing")

    def test_invalid_sha(self):
        with self.assertRaises(audit.InputError):
            audit.source_inputs(ROOT, "web", "main")

    def test_source_head_mismatch(self):
        with patch.object(audit, "git", return_value=b"b" * 40):
            with self.assertRaises(audit.InputError):
                audit.source_inputs(ROOT, "web", SOURCE)

    def test_checkout_crlf_preserves_source_identity(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for name in audit.FILES["web"]:
                p = root / name
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_bytes(b"example\r\n")
            with patch.object(audit, "git", side_effect=[SOURCE.encode(), b"example\n", b"example\n"]):
                values = audit.source_inputs(root, "web", SOURCE)
            self.assertEqual(set(values.values()), {audit.digest(b"example\r\n")})

    def test_changed_source(self):
        with patch.object(audit, "git", side_effect=[SOURCE.encode(), b"wrong"]):
            with self.assertRaisesRegex(audit.InputError, "SOURCE_FILE_CHANGED"):
                audit.source_inputs(ROOT, "web", SOURCE)

    def test_actual_web_inventory_offline(self):
        packages, _ = audit.web_packages(ROOT)
        assert_web_inventory(self, ROOT, packages)
        self.assertTrue(any(p.get("optional") and "arm64" in p.get("platform", {}).get("cpu", [])
                            for p in packages))
        self.assertTrue(any(p["relation"] == "transitive" for p in packages))
        self.assertTrue(any(p["development"] for p in packages))

    def test_actual_nlp_inventory_offline(self):
        packages, limits = audit.nlp_packages(ROOT)
        self.assertTrue(any(p["name"] == "torch" and p["version"] == "2.15.0" for p in packages))
        self.assertTrue(any(p["development"] for p in packages))
        self.assertTrue(any("PARTIAL" in x for x in limits))

    def test_unsupported_requirement(self):
        for raw in [b"demo>=1", b"-r private.txt", b"demo==1; os_name=='nt'", b"demo @ https://private"]:
            with self.subTest(raw=raw), self.assertRaises(audit.InputError):
                audit.pinned_lines(raw)

    def test_conflicting_pin(self):
        with self.assertRaises(audit.InputError):
            audit.pinned_lines(b"demo==1\ndemo==2")

    def test_backend_missing_not_declared_clean(self):
        with self.assertRaisesRegex(audit.InputError, "BACKEND_INPUT_MISSING"):
            audit.backend_packages(ROOT, None, SOURCE, {})

    def test_backend_graph_receipt_mismatch(self):
        with tempfile.TemporaryDirectory() as tmp:
            (Path(tmp) / "scope.json").write_text('{"source_commit":"bad"}')
            with self.assertRaises(audit.InputError):
                audit.backend_packages(ROOT, tmp, SOURCE, {})

    def test_synthetic_backend_graphs(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            receipt_data = {"source_commit": SOURCE, "source_inputs": {}, "task": "n12ExportGraphs",
                            "tool_commit": "b" * 40, "graphs": {}}
            for conf in audit.CONFIGS:
                graph = {"schema": 1, "configuration": conf, "root": "project::",
                         "components": [{"id": "project::", "kind": "project", "group": None,
                                         "name": None, "version": None},
                                        {"id": "module:g:n:1", "kind": "module", "group": "g",
                                         "name": "n", "version": "1"}],
                         "edges": [{"from": "project::", "requested": "g:n:1", "direct": True,
                                    "constraint": False, "selected": "module:g:n:1", "failure": None}]}
                raw = audit.canonical(graph)
                (root / (conf + ".json")).write_bytes(raw)
                receipt_data["graphs"][conf] = audit.digest(raw)
            (root / "scope.json").write_bytes(audit.canonical(receipt_data))
            packages, _, extra = audit.backend_packages(ROOT, root, SOURCE, {})
            self.assertEqual(len(packages), 3)
            self.assertEqual(extra["unresolved"], 0)
            self.assertTrue(all(p["relation"] == "direct" for p in packages))


class PolicyTest(unittest.TestCase):
    def test_workflow_disabled(self):
        text = (ROOT / ".github/workflows/dependency-security-ci.yaml").read_text(encoding="utf-8")
        self.assertIn("if: ${{ false && github.event_name == 'pull_request' && github.base_ref == 'main' }}", text)
        self.assertIn("runs-on: [self-hosted, linux, automation]", text)
        self.assertNotIn("pull_request_target", text)

    def test_events_no_push_scan(self):
        text = (ROOT / ".github/workflows/dependency-security-ci.yaml").read_text()
        condition = re.search(r"if: \$\{\{ (.+) \}\}", text).group(1)
        expression = condition.replace("&&", "and").replace("false", "False")
        expression = expression.replace("github.event_name", "event").replace("github.base_ref", "base")
        tree = ast.parse(expression, mode="eval")
        allowed = (ast.Expression, ast.BoolOp, ast.And, ast.Compare, ast.Eq, ast.Constant, ast.Name, ast.Load)
        self.assertTrue(all(isinstance(n, allowed) for n in ast.walk(tree)))
        for event in ("push", "pull_request", "workflow_dispatch"):
            for base in ("main", "dev", ""):
                self.assertFalse(eval(compile(tree, "<gate>", "eval"), {"__builtins__": {}},
                                      {"event": event, "base": base}))
        self.assertNotIn("\n  push:", text)

    def test_n12_disabled_preserved(self):
        text = (ROOT / ".github/workflows/n12-resolution-audit.yaml").read_text(encoding="utf-8-sig")
        self.assertIn("if: ${{ false }}", text)
        self.assertNotIn("\n  pull_request:", text)

    def test_marker_union_keeps_pin(self):
        self.assertEqual(audit.pinned_lines(b"demo==1 ; sys_platform == 'win32'", True), {"demo": "1"})

    def test_nlp_cannot_claim_full_scope(self):
        p = prepared("nlp")
        p["scope"] = "inventory"
        with self.assertRaises(audit.InputError):
            audit.validate_prepared(p)

    def test_corrupt_scan_input_hash(self):
        p = prepared()
        p["scan_input_sha256"] = "c" * 64
        with self.assertRaises(audit.InputError):
            audit.validate_prepared(p)

    def test_missing_input_hash(self):
        p = prepared()
        p["inputs"].pop(next(iter(p["inputs"])))
        with self.assertRaises(audit.InputError):
            audit.validate_prepared(p)

    def test_package_url_rejected(self):
        with self.assertRaises(audit.InputError):
            audit.package("https://private.invalid/token", "1", "npm")

    def test_bad_time_order(self):
        p = prepared()
        raw = raw_result(p)
        r = receipt(p, raw)
        r["ended_at"] = "2025-01-01T00:00:00Z"
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, r)

    def test_duplicate_result_package(self):
        p = prepared()
        data = json.loads(raw_result(p))
        data["results"][0]["packages"] *= 2
        raw = audit.canonical(data)
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, receipt(p, raw))

    def test_source_changed_after_prepare(self):
        hashes = {p: "b" * 64 for p in audit.FILES["web"]}
        with patch.object(audit, "source_inputs", side_effect=[hashes, {}]):
            with self.assertRaisesRegex(audit.InputError, "SOURCE_CHANGED_DURING_PREPARE"):
                audit.prepare(ROOT, "web", SOURCE)

    def test_no_network_or_scanner_execution(self):
        import ast
        tree = ast.parse((ROOT / "ops/dependency_security.py").read_text())
        imports = {n.names[0].name for n in ast.walk(tree) if isinstance(n, ast.Import)}
        self.assertFalse(imports & {"requests", "urllib", "socket"})
        with patch.object(audit.subprocess, "run") as run:
            self.assertEqual(audit.exit_code(audit.result_status("not_run")), 2)
            run.assert_not_called()



class FinalReviewTest(unittest.TestCase):
    """2.7.1 JSON shape adapted from pkg/models/results.go and official fixtures.
    Source: https://github.com/google/osv-scanner/tree/v2.7.1/internal/scalibrextract/language/osv/osvscannerjson/testdata
    Package coordinates below are synthetic; no scanner results are claimed.
    """
    def web_fixture(self, root, entries=None, declared=None):
        declared = declared or {"demo": "^1.0.0"}
        meta = {"name": "web", "version": "0.0.0", "dependencies": declared}
        entries = entries or {"node_modules/demo": {"version": "1.0.0",
                    "resolved": "https://registry.npmjs.org/demo/-/demo-1.0.0.tgz"}}
        base = root / "apps/web"
        base.mkdir(parents=True)
        (base / "package.json").write_bytes(audit.canonical(meta))
        (base / "package-lock.json").write_bytes(audit.canonical(
            {**meta, "lockfileVersion": 3, "packages": {"": meta, **entries}}))

    def test_alias_is_direct_and_keeps_path(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.web_fixture(root, {"node_modules/alias": {"name": "demo", "version": "1.0.0",
                "resolved": "https://registry.npmjs.org/demo/-/demo-1.0.0.tgz"}},
                {"alias": "npm:demo@1.0.0"})
            rows, _ = audit.web_packages(root)
            self.assertEqual(rows[0]["name"], "demo")
            self.assertEqual(rows[0]["relation"], "direct")
            self.assertEqual(rows[0]["lock_path"], "node_modules/alias")
            self.assertEqual(rows[0]["requested_name"], "alias")

    def test_alias_without_real_name_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.web_fixture(root, {"node_modules/alias": {"version": "1.0.0",
                "resolved": "https://registry.npmjs.org/demo/-/demo-1.0.0.tgz"}},
                {"alias": "npm:demo@1.0.0"})
            with self.assertRaises(audit.InputError):
                audit.web_packages(root)

    def test_nested_scoped_distinct_versions(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.web_fixture(root, {
                "node_modules/@scope/demo": {"version": "1.0.0",
                    "resolved": "https://registry.npmjs.org/@scope/demo/-/demo-1.0.0.tgz"},
                "node_modules/parent/node_modules/@scope/demo": {"version": "2.0.0",
                    "resolved": "https://registry.npmjs.org/@scope/demo/-/demo-2.0.0.tgz"}},
                {"@scope/demo": "^1.0.0"})
            rows, _ = audit.web_packages(root)
            self.assertEqual([p["version"] for p in rows], ["1.0.0", "2.0.0"])
            self.assertEqual([p["relation"] for p in rows], ["direct", "transitive"])
            self.assertEqual(len({p["lock_path"] for p in rows}), 2)

    def test_workspace_and_non_registry_fail(self):
        for row in [{"link": True, "resolved": "workspace"},
                    {"version": "1.0.0", "resolved": "file:../private"},
                    {"version": "1.0.0", "resolved": "git+https://example.invalid"},
                    {"version": "1.0.0", "resolved": "https://example.invalid/a.tgz"}]:
            with self.subTest(row=row), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                self.web_fixture(root, {"node_modules/demo": row})
                with self.assertRaises(audit.InputError):
                    audit.web_packages(root)

    def test_lock_path_traversal_rejected(self):
        for path in ["../node_modules/demo", "/node_modules/demo",
                     "node_modules/demo/../../secret", "folder/node_modules/demo"]:
            with self.subTest(path=path), self.assertRaises(audit.InputError):
                audit.lock_slot(path)

    def test_supported_version_syntax(self):
        for eco, version in [("npm", "1.0.0-beta.1+build"), ("Maven", "1.0.Final"),
                             ("PyPI", "1!2.0rc1.post2.dev3+cpu")]:
            with self.subTest(eco=eco):
                self.assertTrue(audit.valid_version(version, eco))

    def test_unresolved_or_invalid_version_rejected(self):
        for eco, version in [("npm", "^1.0.0"), ("npm", "banana"), ("Maven", "LATEST"),
                             ("PyPI", "not-a-version"), ("PyPI", "1..0")]:
            with self.subTest(eco=eco):
                self.assertFalse(audit.valid_version(version, eco))

    def test_torch_coordinate_is_candidate(self):
        rows, _ = audit.nlp_packages(ROOT)
        row = next(p for p in rows if p["name"] == "torch")
        self.assertEqual(row["distribution_source"], "pytorch-cpu")
        self.assertEqual(row["coordinate_status"], "candidate")

    def test_dev_runtime_different_versions_preserved(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "nlp").mkdir()
            for name in audit.FILES["nlp"]:
                data = (ROOT / name).read_bytes()
                if name.endswith("requirements-dev.txt"):
                    data = data.replace(b"scikit-learn==1.9.1", b"scikit-learn==99.0.0")
                (root / name).write_bytes(data)
            rows, _ = audit.nlp_packages(root)
            versions = {p["version"] for p in rows if p["name"] == "scikit-learn"}
            self.assertEqual(versions, {"1.9.1", "99.0.0"})

    def test_marker_multiple_versions_fail_explicitly(self):
        with self.assertRaisesRegex(audit.InputError, "CONFLICTING_PIN"):
            audit.pinned_lines(b"demo==1 ; sys_platform == 'win32'\ndemo==2 ; sys_platform == 'linux'", True)

    def test_osv_json_without_vulnerabilities_is_not_full_query_proof(self):
        p = prepared()
        # 2.7.1 omitempty: empty vulnerability/group fields may be absent.
        raw = audit.canonical({"results": [{"source": {"path": "/private/input", "type": "lockfile"},
                              "packages": p["scan_input"]["results"][0]["packages"]}],
                              "experimental_config": {"licenses": {"summary": False, "allowlist": None}}})
        r = audit.normalize(p, raw, receipt(p, raw))
        self.assertEqual(r["status"], "partial")
        self.assertEqual(r["finding_status"], "none_reported")
        self.assertFalse(r["provenance_verified"])
        self.assertTrue(r["source_hash_linkage_verified"])
        self.assertEqual(audit.exit_code(r), 2)

    def test_zero_exit_with_suppressed_vulnerability_is_supported(self):
        p = prepared()
        data = json.loads(raw_result(p, [{"id": "GHSA-demo"}]))
        data["results"][0]["packages"][0]["groups"] = [{
            "ids": ["GHSA-demo"], "aliases": None, "max_severity": "0",
            "experimental_analysis": {"GHSA-demo": {"called": False, "unimportant": False}}}]
        raw = audit.canonical(data)
        r = audit.normalize(p, raw, receipt(p, raw, 0))
        self.assertEqual(r["finding_status"], "found")
        self.assertEqual(r["status"], "partial")

    def test_zero_exit_without_suppression_evidence_fails(self):
        p = prepared()
        raw = raw_result(p, [{"id": "GHSA-demo"}])
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, receipt(p, raw, 0))

    def test_network_error_with_partial_json_not_clean(self):
        p = prepared()
        raw = raw_result(p, [{"id": "GHSA-demo"}])
        r = receipt(p, raw, 127)
        r["outcome"] = "network_failed"
        result = audit.normalize(p, raw, r)
        self.assertEqual(result["status"], "network_failed")
        self.assertEqual(audit.exit_code(result), 2)
        self.assertEqual(result["finding_status"], "unverified")

    def test_unknown_exit_with_valid_partial_json_not_clean(self):
        p = prepared()
        raw = raw_result(p, [{"id": "GHSA-demo"}])
        self.assertEqual(audit.normalize(p, raw, receipt(p, raw, 129))["status"], "tool_failed")

    def test_valid_cvss_vector(self):
        vector = "CVSS:3.1/AV:N/AC:L/PR:N/UI:N/S:U/C:H/I:H/A:H"
        self.assertTrue(audit.valid_severity("CVSS_V3", vector))
        p = prepared()
        raw = raw_result(p, [{"id": "GHSA-demo", "severity": [{"type": "CVSS_V3", "score": vector}]}])
        r = audit.normalize(p, raw, receipt(p, raw, 1))
        self.assertEqual(r["findings"][0]["advisories"][0]["severity"][0]["score"], vector)

    def test_invalid_cvss_rejected(self):
        for kind, value in [("CVSS_V3", "garbage"), ("CVSS_V3", "CVSS:3.1/AV:N"),
                            ("CVSS_V3", "CVSS:3.1/AV:NA/AC:L/PR:N/UI:N/S:U/C:H/I:H/A:H"),
                            ("unknown", "9.9")]:
            with self.subTest(value=value):
                self.assertFalse(audit.valid_severity(kind, value))

    def test_invalid_cvss_optional_metric(self):
        vector = "CVSS:3.1/AV:N/AC:L/PR:N/UI:N/S:U/C:H/I:H/A:H"
        self.assertFalse(audit.valid_severity("CVSS_V3", vector + "/E:garbage"))
        self.assertTrue(audit.valid_severity("CVSS_V3", vector + "/E:H"))

    def test_git_fix_not_release_version(self):
        p = prepared()
        vuln = {"id": "GHSA-demo", "affected": [{"package": {"name": "demo", "ecosystem": "npm"},
                "ranges": [{"type": "GIT", "events": [{"fixed": "c" * 40}]}]}]}
        raw = raw_result(p, [vuln])
        r = audit.normalize(p, raw, receipt(p, raw, 1))
        self.assertEqual(r["findings"][0]["advisories"][0]["fixed_versions"], [])

    def test_invalid_fixed_version_rejected(self):
        p = prepared()
        vuln = {"id": "GHSA-demo", "affected": [{"package": {"name": "demo", "ecosystem": "npm"},
                "ranges": [{"type": "SEMVER", "events": [{"fixed": "not-a-version"}]}]}]}
        raw = raw_result(p, [vuln])
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, receipt(p, raw, 1))

    def test_withdrawn_advisory_not_confirmed_finding(self):
        p = prepared()
        raw = raw_result(p, [{"id": "GHSA-demo", "withdrawn": "2026-01-01T00:00:00Z"}])
        with self.assertRaises(audit.InputError):
            audit.normalize(p, raw, receipt(p, raw, 1))

    def test_backend_extra_configuration_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = {"source_commit": SOURCE, "source_inputs": {}, "tool_commit": "b" * 40,
                 "task": "n12ExportGraphs", "graphs": dict.fromkeys((*audit.CONFIGS, "other"), "c" * 64)}
            (Path(tmp) / "scope.json").write_bytes(audit.canonical(r))
            with self.assertRaisesRegex(audit.InputError, "GRAPH_CONFIGURATIONS"):
                audit.backend_packages(ROOT, tmp, SOURCE, {})

    def test_backend_missing_configuration_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            r = {"source_commit": SOURCE, "source_inputs": {}, "tool_commit": "b" * 40,
                 "task": "n12ExportGraphs", "graphs": {"runtimeClasspath": "c" * 64}}
            (Path(tmp) / "scope.json").write_bytes(audit.canonical(r))
            with self.assertRaises(audit.InputError):
                audit.backend_packages(ROOT, tmp, SOURCE, {})

    def test_forged_receipt_cannot_authenticate_origin(self):
        p = prepared()
        raw = raw_result(p)
        r = audit.normalize(p, raw, receipt(p, raw))
        self.assertFalse(r["provenance_verified"])
        self.assertEqual(r["execution_status"], "reported_completed")
        self.assertEqual(audit.exit_code(r), 2)

    def test_oversized_file_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "large"
            path.write_bytes(b"x" * 129)
            with patch.object(audit, "MAX_BYTES", 128), self.assertRaises(audit.InputError):
                audit.read_file(path)

    def test_deep_json_rejected_before_parse(self):
        with self.assertRaisesRegex(audit.InputError, "DEPTH"):
            audit.loads(b"[" * 65 + b"0" + b"]" * 65)

    def test_json_token_limit(self):
        with patch.object(audit, "MAX_JSON_TOKENS", 3), self.assertRaises(audit.InputError):
            audit.loads(b'{"a":[1,2,3]}')

    def test_invalid_utf8_and_truncated_json(self):
        for raw in [b"\xff", b'{"results":[']:
            with self.subTest(raw=raw), self.assertRaises(audit.InputError):
                audit.loads(raw)

    def test_reparse_flag_refused(self):
        import stat
        from types import SimpleNamespace
        value = SimpleNamespace(st_mode=stat.S_IFDIR, st_file_attributes=0x400)
        with patch.object(Path, "lstat", return_value=value), self.assertRaises(audit.InputError):
            audit.checked_path("synthetic/result")

    def test_symlink_ancestor_refused(self):
        import stat
        from types import SimpleNamespace
        value = SimpleNamespace(st_mode=stat.S_IFLNK, st_file_attributes=0)
        with patch.object(Path, "lstat", return_value=value), self.assertRaises(audit.InputError):
            audit.checked_path("synthetic/result")

    def test_cli_arguments_do_not_echo_secrets(self):
        import contextlib
        import io
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            self.assertEqual(audit.main(["--private=TOKEN-SECRET"]), 2)
        self.assertNotIn("TOKEN-SECRET", output.getvalue())

    def test_output_posix_permissions(self):
        import os
        import stat
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "output"
            audit.write_new(path, {"status": "not_run"})
            if os.name != "nt":
                self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600)

    def test_output_traversal_refused(self):
        with self.assertRaises(audit.InputError):
            audit.write_new(Path("synthetic") / ".." / "outside", {})

    def test_json_strings_do_not_count_as_nesting(self):
        raw = audit.canonical({"text": "[" * 100 + '{"quoted": "example"}'})
        self.assertEqual(audit.loads(raw)["text"][:100], "[" * 100)


    def test_cli_unknown_value_not_echoed_after_valid_command(self):
        import contextlib
        import io
        output = io.StringIO()
        with contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            status = audit.main(["prepare", "--root", ".", "--service", "web",
                                 "--source-sha", SOURCE, "--output", "unused",
                                 "--unexpected=TOKEN-SECRET"])
        self.assertEqual(status, 2)
        data = json.loads(output.getvalue())
        self.assertEqual(data["error_code"], "INVALID_ARGUMENTS")
        self.assertNotIn("TOKEN-SECRET", output.getvalue())

    def test_missing_backend_cli_has_machine_readable_state(self):
        import contextlib
        import io
        output = io.StringIO()
        with patch.object(audit, "source_inputs", return_value={}), contextlib.redirect_stdout(output):
            status = audit.main(["prepare", "--root", ".", "--service", "backend",
                                 "--source-sha", SOURCE, "--output", "unused"])
        self.assertEqual(status, 2)
        self.assertEqual(json.loads(output.getvalue())["status"], "input_missing")
class DynamicWebInventoryTest(unittest.TestCase):
    def fixture(self, root):
        # Fixed fixtures stay explicit; none of these numbers describe repository dependencies.
        FinalReviewTest().web_fixture(root)

    def read(self, root):
        path = root / "apps/web/package-lock.json"
        return json.loads(path.read_text(encoding="utf-8"))

    def save(self, root, lock):
        (root / "apps/web/package-lock.json").write_text(json.dumps(lock), encoding="utf-8")

    def extra(self, version="2.0.0"):
        return {"version": version, "resolved": "https://registry.npmjs.org/extra/-/extra-" + version + ".tgz"}

    def test_package_addition(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            lock = self.read(root)
            lock["packages"]["node_modules/extra"] = self.extra()
            self.save(root, lock)
            rows, _ = audit.web_packages(root)
            assert_web_inventory(self, root, rows)
            self.assertEqual(len(rows), 2)

    def test_package_removal(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            lock = self.read(root)
            lock["packages"]["node_modules/extra"] = self.extra()
            self.save(root, lock)
            before, _ = audit.web_packages(root)
            del lock["packages"]["node_modules/extra"]
            self.save(root, lock)
            after, _ = audit.web_packages(root)
            assert_web_inventory(self, root, after)
            self.assertEqual(len(before) - len(after), 1)

    def test_version_change(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            lock = self.read(root)
            lock["packages"]["node_modules/demo"]["version"] = "1.1.0"
            lock["packages"]["node_modules/demo"]["resolved"] = "https://registry.npmjs.org/demo/-/demo-1.1.0.tgz"
            self.save(root, lock)
            rows, _ = audit.web_packages(root)
            assert_web_inventory(self, root, rows)
            self.assertEqual(rows[0]["version"], "1.1.0")

    def test_same_coordinate_multiple_paths(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            lock = self.read(root)
            lock["packages"]["node_modules/parent/node_modules/demo"] = copy.deepcopy(
                lock["packages"]["node_modules/demo"])
            self.save(root, lock)
            rows, _ = audit.web_packages(root)
            assert_web_inventory(self, root, rows)
            self.assertEqual(len(rows), 2)
            self.assertEqual(len({(p["name"], p["version"]) for p in rows}), 1)

    def test_missing_occurrence_detected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            with self.assertRaises(AssertionError):
                assert_web_inventory(self, root, [])

    def test_duplicate_occurrence_detected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            rows, _ = audit.web_packages(root)
            with self.assertRaises(AssertionError):
                assert_web_inventory(self, root, rows + copy.deepcopy(rows))

    def test_extra_occurrence_detected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            rows, _ = audit.web_packages(root)
            extra = copy.deepcopy(rows[0]); extra["lock_path"] = "node_modules/unexpected"
            with self.assertRaises(AssertionError):
                assert_web_inventory(self, root, rows + [extra])

    def test_root_occurrence_detected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            rows, _ = audit.web_packages(root)
            wrong = copy.deepcopy(rows[0]); wrong["lock_path"] = ""
            with self.assertRaises(AssertionError):
                assert_web_inventory(self, root, rows + [wrong])

    def test_wrong_coordinate_detected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            rows, _ = audit.web_packages(root)
            rows[0]["version"] = "9.0.0"
            with self.assertRaises(AssertionError):
                assert_web_inventory(self, root, rows)

    def test_empty_lock_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            self.save(root, {})
            with self.assertRaises(audit.InputError):
                audit.web_packages(root)

    def test_malformed_lock_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp); self.fixture(root)
            (root / "apps/web/package-lock.json").write_text("{", encoding="utf-8")
            with self.assertRaises(audit.InputError):
                audit.web_packages(root)


if __name__ == "__main__":
    unittest.main()

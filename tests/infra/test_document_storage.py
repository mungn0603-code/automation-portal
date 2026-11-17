"""No Docker: filesystem checks in fresh temp roots, mocked UID/launch calls."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

SCRIPTS = Path(__file__).resolve().parents[2] / "infra/scripts"
sys.path.insert(0, str(SCRIPTS))
import check_document_storage as storage
import application_compose as application


class StorageFixture:
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(dir=os.environ.get("PUBLIC") if os.name == "nt" else None)
        self.addCleanup(self.tmp.cleanup)
        self.base = Path(self.tmp.name)
        self.root = self.base / "repository"
        self.root.mkdir()
        self.allowed = self.base / "pdf-only"
        self.allowed.mkdir()
        self.pdf = self.allowed / "space \ud55c\uae00" / "nested"
        self.pdf.mkdir(parents=True)
        self.protected = self.base / "backups"
        self.protected.mkdir()

    def inspect(self, path=None, **kwargs):
        return storage.inspect_storage(str(self.pdf if path is None else path),
            allowed_root=kwargs.get("allowed", str(self.allowed)),
            project_root=self.root, protected_roots=kwargs.get("protected", [self.protected]))



class DocumentStorageTests(StorageFixture, unittest.TestCase):
    def test_normal_unicode_spaces_nested_directory(self):
        self.assertEqual(self.inspect().path, self.pdf)
        self.inspect().recheck()

    def test_relative_path_uses_first_compose_directory_not_cwd(self):
        # Relative traversal is deliberately refused; canonical absolute outside
        # repository is the deployment form. A valid relative child can still be
        # resolved against a separate first-file directory by the low-level API.
        self.assertEqual(storage.absolute("child", self.base), self.base / "child")
        with self.assertRaises(storage.StorageError):
            self.inspect("../pdf-only/space \ud55c\uae00/nested")

    def test_missing_never_created(self):
        p = self.allowed / "missing"
        with self.assertRaises(storage.StorageError):
            self.inspect(p)
        self.assertFalse(p.exists())

    def test_file_refused(self):
        p = self.allowed / "file"
        p.write_bytes(b"synthetic")
        with self.assertRaisesRegex(storage.StorageError, "type"):
            self.inspect(p)

    def test_outside_and_traversal_refused(self):
        for p in [self.protected, self.allowed / ".." / "backups"]:
            with self.subTest(p=p), self.assertRaises(storage.StorageError):
                self.inspect(p)

    def test_missing_allowed_root_env_and_protection(self):
        for kwargs in [{"allowed": None}, {"allowed": "relative"}, {"protected": []}]:
            with self.subTest(kwargs=kwargs), self.assertRaises(storage.StorageError):
                self.inspect(**kwargs)
        with self.assertRaises(storage.StorageError):
            self.inspect("")

    def test_protected_and_overbroad_root_refused(self):
        with self.assertRaises(storage.StorageError):
            self.inspect(allowed=str(self.base))
        with self.assertRaises(storage.StorageError):
            self.inspect(protected=[self.pdf])
        (self.allowed / ".git").write_text("gitdir: synthetic")
        with self.assertRaises(storage.StorageError):
            self.inspect()

    def test_symlink_parent_and_final_refused(self):
        link = self.allowed / "link"
        try:
            link.symlink_to(self.pdf.parent, target_is_directory=True)
        except OSError:
            self.skipTest("OS does not permit unprivileged symlinks")
        for p in [link, link / "nested"]:
            with self.subTest(p=p), self.assertRaisesRegex(storage.StorageError, "symlink"):
                self.inspect(p)

    def test_identity_replacement_refused(self):
        checked = self.inspect()
        self.pdf.rename(self.pdf.with_name("old"))
        self.pdf.mkdir()
        with self.assertRaisesRegex(storage.StorageError, "identity"):
            checked.recheck()

    @unittest.skipUnless(os.name == "posix", "Real POSIX permission semantics required")
    def test_uid_probe_mock_success_uses_exact_mount_and_cleans_nonce(self):
        run = Mock(side_effect=[subprocess.CompletedProcess([], 0, "unix:///var/run/docker.sock\n", ""),
                                subprocess.CompletedProcess([], 0, "", "")])
        with patch.dict(os.environ, {}, clear=True):
            storage.uid_probe(self.inspect(), "trusted:local", runner=run)
        cmd = run.call_args.args[0]
        self.assertIn("--network=none", cmd)
        self.assertIn("--pull=never", cmd)
        self.assertIn("--user=10001:10001", cmd)
        self.assertIn(f"type=bind,source={self.pdf},target=/data/documents", cmd)
        self.assertFalse(list(self.pdf.iterdir()))

    @unittest.skipUnless(os.name == "posix", "Real POSIX permission semantics required")
    def test_uid_readonly_or_permission_failure_refused_and_nonce_removed(self):
        for reason in ["read-only", "permission denied"]:
            run = Mock(side_effect=[subprocess.CompletedProcess([], 0, "unix:///var/run/docker.sock", ""),
                                    subprocess.CompletedProcess([], 1, "", reason)])
            with patch.dict(os.environ, {}, clear=True), self.assertRaisesRegex(storage.StorageError, "UID"):
                storage.uid_probe(self.inspect(), "trusted:local", runner=run)
            self.assertFalse(list(self.pdf.iterdir()))

    @unittest.skipUnless(os.name == "posix", "Local Unix socket probe is Linux-only")
    def test_remote_context_denied_before_probe_container(self):
        run = Mock(return_value=subprocess.CompletedProcess([], 0, "ssh://remote", ""))
        with patch.dict(os.environ, {}, clear=True), self.assertRaisesRegex(storage.StorageError, "daemon"):
            storage.uid_probe(self.inspect(), "trusted:local", runner=run)
        self.assertEqual(run.call_count, 1)
        self.assertFalse(list(self.pdf.iterdir()))

    @unittest.skipUnless(os.name == "posix", "POSIX probe timeout path")
    def test_probe_timeout_refused_nonce_removed(self):
        run = Mock(side_effect=[subprocess.CompletedProcess([], 0, "unix:///var/run/docker.sock", ""),
                                subprocess.TimeoutExpired("probe", 30)])
        with patch.dict(os.environ, {}, clear=True), self.assertRaisesRegex(storage.StorageError, "TimeoutExpired"):
            storage.uid_probe(self.inspect(), "trusted:local", runner=run)
        self.assertFalse(list(self.pdf.iterdir()))

    @unittest.skipUnless(os.name == "posix", "POSIX UID probe cleanup path")
    def test_primary_uid_error_preserved_when_nonce_cleanup_fails(self):
        run = Mock(side_effect=[subprocess.CompletedProcess([], 0, "unix:///var/run/docker.sock", ""),
                                subprocess.CompletedProcess([], 1, "", "do not echo token")])
        checked = self.inspect()
        with patch.dict(os.environ, {}, clear=True), patch.object(Path, "unlink", side_effect=PermissionError), \
                patch("sys.stderr") as stderr, self.assertRaisesRegex(storage.StorageError, "UID"):
            storage.uid_probe(checked, "trusted:local", runner=run)
        self.assertIn("primary failure preserved", str(stderr.write.call_args_list))

    def test_cannot_claim_uid_success_on_windows(self):
        run = Mock()
        checked = self.inspect()
        with patch.object(storage.os, "name", "nt"), self.assertRaisesRegex(storage.StorageError, "Linux/WSL"):
            storage.uid_probe(checked, "trusted:local", runner=run)
        run.assert_not_called()


class ApplicationLaunchTests(StorageFixture, unittest.TestCase):
    # Reuse only setUp/helpers, not duplicate inherited test cases in discovery.
    def setUp(self):
        super().setUp()
        (self.base / "db").mkdir()
        self.env = self.base / "application.env"
        self.env.write_text("API_DOCUMENTS_HOST_DIR='" + self.pdf.as_posix() + "'\n"
                            "POSTGRES_DATA_DIR=" + (self.base / "db").as_posix() + "\n", encoding="utf-8")
        self.render = Mock(side_effect=self.render_config)
        self.launch = Mock(return_value=subprocess.CompletedProcess([], 0, "", ""))
        self.probe = Mock()

    def render_config(self, cmd, **kw):
        services = {"db": {}, "api": {"image": "trusted:local", "volumes": [
            {"type": "bind", "source": str(self.pdf), "target": "/data/documents"}]}, "web": {}}
        if str(self.root / "infra/compose/application.yaml") not in cmd:
            services = {"db": {}}
        if "nlp" in cmd:
            services["nlp"] = {}
        return subprocess.CompletedProcess(cmd, 0, json.dumps({"services": services}), "")

    def args(self, *parts):
        return application.parser().parse_args(["--env-file", str(self.env),
            "--project-name", "ax-test-unique", "--allowed-root", str(self.allowed),
            "--protected-root", str(self.protected), *parts])

    def execute(self, args):
        return application.execute(args, root=self.root, environ={}, render=self.render,
                                   launch=self.launch, probe=self.probe)

    def test_success_one_launch_and_identical_frozen_mount(self):
        self.execute(self.args("up", "api"))
        self.launch.assert_called_once()
        actual = json.loads(self.launch.call_args.kwargs["input"])
        self.assertEqual(actual["services"]["api"]["volumes"][0]["source"], str(self.pdf))
        self.probe.assert_called_once()

    def test_missing_path_zero_docker_and_zero_launch(self):
        missing = self.allowed / "missing"
        self.env.write_text("API_DOCUMENTS_HOST_DIR=" + missing.as_posix(), encoding="utf-8")
        with self.assertRaises(storage.StorageError):
            self.execute(self.args("up", "api"))
        self.render.assert_not_called()
        self.probe.assert_not_called()
        self.launch.assert_not_called()
        self.assertFalse(missing.exists())

    def test_uid_failure_zero_launch(self):
        self.probe.side_effect = storage.StorageError("UID: denied")
        with self.assertRaises(storage.StorageError):
            self.execute(self.args("up", "api"))
        self.launch.assert_not_called()

    def test_web_dependency_up_create_run_all_require_check(self):
        for parts in [("up", "web"), ("create", "api"), ("run", "api"), ("up",)]:
            with self.subTest(parts=parts):
                self.probe.reset_mock()
                self.execute(self.args(*parts))
                self.probe.assert_called_once()

    def test_nlp_overlay_keeps_check_and_fixed_file_list(self):
        self.execute(self.args("--nlp", "up", "api"))
        cmd = self.render.call_args.args[0]
        self.assertIn(str(self.root / "infra/compose/nlp.yaml"), cmd)
        self.probe.assert_called_once()
        self.launch.assert_called_once()

    def test_db_only_and_no_deps_web_do_not_probe(self):
        for parts in [("up", "db"), ("up", "web", "--no-deps")]:
            self.execute(self.args(*parts))
        self.probe.assert_not_called()

    def test_db_only_without_pdf_variable_or_allowroot_uses_db_files_only(self):
        self.env.write_text("", encoding="utf-8")
        a = self.args("up", "db")
        a.allowed_root = None
        a.protected_root = []
        self.execute(a)
        self.assertNotIn(str(self.root / "infra/compose/application.yaml"), self.render.call_args.args[0])
        self.probe.assert_not_called()
        self.launch.assert_called_once()

    def test_config_no_probe_or_launch(self):
        self.execute(self.args("config"))
        self.probe.assert_not_called()
        self.launch.assert_not_called()
        self.assertIn("--quiet", self.render.call_args.args[0])

    def test_missing_allowroot_and_env_fail_before_render(self):
        a = self.args("up", "api")
        a.allowed_root = None
        with self.assertRaises(storage.StorageError):
            self.execute(a)
        self.env.write_text("")
        with self.assertRaises(storage.StorageError):
            self.execute(self.args("up", "api"))
        self.render.assert_not_called()
        self.launch.assert_not_called()

    def test_rendered_mount_mismatch_refused(self):
        self.render.side_effect = None
        self.render.return_value = subprocess.CompletedProcess([], 0, json.dumps({"services": {
            "db": {}, "web": {}, "api": {"image": "local", "volumes": []}}}), "")
        with self.assertRaisesRegex(storage.StorageError, "mount"):
            self.execute(self.args("up", "api"))
        self.launch.assert_not_called()

    def test_toctou_after_probe_refused(self):
        def replace(*args):
            self.pdf.rename(self.pdf.with_name("old"))
            self.pdf.mkdir()
        self.probe.side_effect = replace
        with self.assertRaisesRegex(storage.StorageError, "identity"):
            self.execute(self.args("up", "api"))
        self.launch.assert_not_called()

    def test_ambiguous_interpolated_path_and_override_refused(self):
        self.env.write_text("API_DOCUMENTS_HOST_DIR=${HOME}/documents")
        with self.assertRaises(storage.StorageError):
            self.execute(self.args("up", "api"))
        self.render.assert_not_called()

    def test_explicit_backup_protection_required_before_docker(self):
        a = self.args("up", "api")
        a.protected_root = []
        with self.assertRaisesRegex(storage.StorageError, "protected-root"):
            self.execute(a)
        self.render.assert_not_called()
        self.launch.assert_not_called()

    def test_env_precedence_and_path_ambiguity(self):
        values = application.path_values(self.env, {"API_DOCUMENTS_HOST_DIR": "/explicit"})
        self.assertEqual(values["API_DOCUMENTS_HOST_DIR"], "/explicit")
        self.env.write_text("API_DOCUMENTS_HOST_DIR=/one\nAPI_DOCUMENTS_HOST_DIR=/two", encoding="utf-8")
        with self.assertRaisesRegex(storage.StorageError, "duplicate"):
            application.path_values(self.env, {})

    def test_config_error_never_echoes_sensitive_diagnostics(self):
        self.render.side_effect = None
        self.render.return_value = subprocess.CompletedProcess([], 1, "private-password", "private-token")
        with self.assertRaises(storage.StorageError) as result:
            self.execute(self.args("up", "api"))
        self.assertNotIn("private-", str(result.exception))
        self.launch.assert_not_called()

    def test_unknown_services_and_run_overrides_rejected(self):
        for parts in [("up", "foreign"), ("run", "api", "foreign")]:
            with self.subTest(parts=parts), self.assertRaises(storage.StorageError):
                self.execute(self.args(*parts))
        self.launch.assert_not_called()


if __name__ == "__main__":
    unittest.main()

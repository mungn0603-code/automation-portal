"""Guards against missing-object false positives and accidental live-DB use."""
import importlib.util
from pathlib import Path
import subprocess
import unittest

spec = importlib.util.spec_from_file_location("d03", Path(__file__).with_name("d03_permissions.py"))
d03 = importlib.util.module_from_spec(spec)
spec.loader.exec_module(d03)


class D03Tests(unittest.TestCase):
    def test_missing_object_cannot_pass_as_permission_denied(self):
        result = subprocess.CompletedProcess([], 3, b"", b'ERROR: 42P01: relation does not exist\n')
        d03.require_sqlstate(result, "42P01")
        with self.assertRaises(RuntimeError):
            d03.require_sqlstate(result, "42501")

    def test_permission_denied_requires_exact_sqlstate_and_failure(self):
        denied = subprocess.CompletedProcess([], 3, b"", b'ERROR: 42501: permission denied\n')
        d03.require_sqlstate(denied, "42501")
        for result in (subprocess.CompletedProcess([], 0, b"", denied.stderr),
                       subprocess.CompletedProcess([], 1, b"", b'connection failed'),
                       subprocess.CompletedProcess([], 3, b"", b'ERROR: 42703: column missing')):
            with self.assertRaises(RuntimeError):
                d03.require_sqlstate(result, "42501")

    def test_repository_storage_is_rejected(self):
        with self.assertRaisesRegex(RuntimeError, "outside the repository"):
            d03.outside_repository(d03.ROOT / "infra/runtime/d03")

    def test_test_guard_has_no_writes_and_shared_policy_never_changes_existing_password_or_owner(self):
        sql = (d03.SQL_DIR / "d03-role-schema.sql").read_text(encoding="utf-8")
        self.assertIn("BEGIN READ ONLY",sql)
        self.assertIn("d03_restore_admin", sql)
        self.assertNotRegex(sql, r"(?i)\b(?:TO|FROM)\s+PUBLIC\b")
        sql = d03.permissions.POLICY.read_text(encoding='utf-8')
        self.assertIn('REVOKE USAGE ON SCHEMA public FROM PUBLIC',sql)
        self.assertNotRegex(sql, r"(?i)ALTER\s+ROLE[^;]*PASSWORD")
        self.assertNotRegex(sql, r"(?i)ALTER[^;]*OWNER\s+TO")


if __name__ == "__main__":
    unittest.main()

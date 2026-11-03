"""Read-only default, explicit authorization, credentials and injection guards."""
import importlib.util
import json
from pathlib import Path
import secrets
import subprocess
import unittest
from unittest.mock import patch

spec=importlib.util.spec_from_file_location('policy_tool',Path(__file__).resolve().parents[2]/'ops/nlp_permissions.py')
tool=importlib.util.module_from_spec(spec)
spec.loader.exec_module(tool)


class PolicyToolTests(unittest.TestCase):
    def setUp(self):
        self.policy=tool.config('test_db','test_admin','automation_portal')

    def test_default_is_readonly_and_never_includes_supplied_password(self):
        password=secrets.token_hex(32)
        sql=tool.build_sql(self.policy,password=password)
        self.assertTrue(sql.startswith('BEGIN READ ONLY;'))
        self.assertNotIn(password,sql)

    def test_apply_requires_explicit_authorization_before_connection(self):
        with patch.object(tool.subprocess,'run') as run:
            with self.assertRaises(ValueError):
                tool.execute(['docker','compose'],self.policy,apply=True)
        run.assert_not_called()

    def test_admin_resolution_and_database_work_are_bounded_per_transaction(self):
        sql=tool.build_sql(self.policy)
        self.assertIn('SET LOCAL search_path=pg_catalog;',sql)
        self.assertIn("SET LOCAL lock_timeout='5s';",sql)
        self.assertIn("SET LOCAL statement_timeout='60s';",sql)
        self.assertIn("SET LOCAL idle_in_transaction_session_timeout='60s';",sql)

    def test_identifiers_and_policy_role_collisions_are_rejected(self):
        for name in ('bad; DROP ROLE x','MixedCase','x'*64):
            with self.assertRaises(ValueError):
                tool.config(name,'test_admin','automation_portal')
        with self.assertRaises(ValueError):
            tool.config('db','admin','automation_portal',nlp_role='automation_portal')
        with self.assertRaises(ValueError):
            tool.config('db','admin','automation_portal',public_roles=['automation_portal_nlp'])

    def test_newline_password_is_rejected(self):
        with self.assertRaises(ValueError):
            tool.build_sql(self.policy,apply=True,password='secret\nvalue',allow_public_usage_revoke=True)

    def test_existing_password_not_sent_in_apply_or_argv(self):
        password=secrets.token_hex(32)
        plan=subprocess.CompletedProcess([],0,json.dumps({'needs_new_password':False}).encode(),b'')
        applied=subprocess.CompletedProcess([],0,b'{"mode":"applied"}',b'')
        with patch.object(tool.subprocess,'run',side_effect=[plan,applied]) as run:
            tool.execute(['docker','compose'],self.policy,apply=True,password=password,allow_public_usage_revoke=True)
        for call in run.call_args_list:
            self.assertNotIn(password,repr(call.args[0]))
            self.assertNotIn(password.encode(),call.kwargs['input'])

    def test_password_logging_risk_blocks_apply(self):
        plan=subprocess.CompletedProcess([],0,b'{"needs_new_password":true,"password_logging_safe":false}',b'')
        with patch.object(tool.subprocess,'run',return_value=plan) as run:
            with self.assertRaisesRegex(ValueError,'logging'):
                tool.execute(['docker','compose'],self.policy,apply=True,password=secrets.token_hex(32),allow_public_usage_revoke=True)
        self.assertEqual(run.call_count,1)

    def test_new_password_error_is_redacted(self):
        password=secrets.token_hex(32)
        plan=subprocess.CompletedProcess([],0,b'{"needs_new_password":true,"password_logging_safe":true}',b'')
        failure=subprocess.CompletedProcess([],1,b'',('ERROR: '+password).encode())
        with patch.object(tool.subprocess,'run',side_effect=[plan,failure]):
            with self.assertRaises(RuntimeError) as caught:
                tool.execute(['docker','compose'],self.policy,apply=True,password=password,allow_public_usage_revoke=True)
        self.assertNotIn(password,str(caught.exception))
        self.assertIn('[REDACTED]',str(caught.exception))

    def test_escaped_password_and_error_logging_are_protected(self):
        password = "quote'and\\slash" + secrets.token_hex(16)
        escaped = password.replace("'", "''")
        plan = subprocess.CompletedProcess([], 0, b'{"needs_new_password":true,"password_logging_safe":true}', b'')
        failure = subprocess.CompletedProcess([], 1, b'', ('CONTEXT: PASSWORD ' + escaped).encode())
        with patch.object(tool.subprocess, 'run', side_effect=[plan, failure]) as run:
            with self.assertRaises(RuntimeError) as caught:
                tool.execute(['docker','compose'], self.policy, apply=True, password=password,
                             allow_public_usage_revoke=True)
        self.assertNotIn(escaped, str(caught.exception))
        self.assertIn('[REDACTED]', str(caught.exception))
        payload = run.call_args_list[1].kwargs['input'].decode()
        self.assertIn("SET LOCAL log_min_error_statement='panic';", payload)
        self.assertIn("SET LOCAL log_error_verbosity='terse';", payload)
        self.assertNotIn('log_min_error_statement', tool.build_sql(self.policy))

    def test_cli_apply_requires_explicit_project_before_connection(self):
        args = ['nlp_permissions.py', '--expect-database', 'test_db', '--expect-admin', 'test_admin',
                '--apply', '--allow-public-usage-revoke']
        with patch.object(tool.sys, 'argv', args), patch.object(tool.subprocess, 'run') as run:
            with patch.object(tool.sys, 'stderr'), self.assertRaises(SystemExit) as caught:
                tool.main()
        self.assertEqual(caught.exception.code, 2)
        run.assert_not_called()


if __name__=='__main__':
    unittest.main()

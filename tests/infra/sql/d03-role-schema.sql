-- Test-target guard only. Shared policy: ops/nlp_permissions.py.
-- Never run against development or operation databases.
BEGIN READ ONLY;
DO $guard$
BEGIN
  IF (current_database(),current_user) NOT IN
      (('automation_portal_flyway_test','automation_portal'),('d03_restore_test','d03_restore_admin')) THEN
    RAISE EXCEPTION 'D03 policy requires an isolated D03 test database/admin';
  END IF;
END $guard$;
COMMIT;

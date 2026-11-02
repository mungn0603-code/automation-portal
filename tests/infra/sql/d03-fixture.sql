-- Run only after D03 role/schema provisioning, before backup.
BEGIN;
DO $guard$
BEGIN
  IF current_database() <> 'automation_portal_flyway_test' OR current_user <> 'automation_portal' THEN
    RAISE EXCEPTION 'D03 fixture requires the isolated source database/admin';
  END IF;
END $guard$;
SET LOCAL ROLE d03_nlp_owner;
CREATE TABLE nlp.permission_probe (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  body text NOT NULL
);
INSERT INTO nlp.permission_probe(body) VALUES ('한글 NLP 백업·복원 검증');
-- Created AFTER policy application: exercises creator-specific default ACLs.
CREATE TABLE nlp.future_probe (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  body text NOT NULL
);
INSERT INTO nlp.future_probe(body) VALUES ('향후 NLP 객체 권한 검증');
COMMIT;

-- Synthetic constraints probe: only isolated test source DB; all rows rolled back.
BEGIN;
DO $guard$ BEGIN
  IF current_database() <> 'automation_portal_flyway_test' THEN
    RAISE EXCEPTION 'V2 constraints require the isolated source database';
  END IF;
  IF EXISTS (SELECT FROM information_schema.columns WHERE table_schema='public'
             AND table_name='org_units' AND column_name='code') THEN
    RAISE EXCEPTION 'V2 did not remove org_units.code';
  END IF;
END $guard$;
-- Explicit ID avoids advancing the businesses identity used by the restore test.
INSERT INTO businesses(id,name) OVERRIDING SYSTEM VALUE VALUES (999,'infra-second-business');
INSERT INTO user_roles(user_id,role,scope_type,org_unit_id,leader_type,created_at)
VALUES (1,'LEADER','ORG_UNIT',1,'ORG_UNIT',now());
-- V5부터 영역 리더는 fixture 영역을 명시한다. V2~V4 검증도 유지한다.
DO $leader$ BEGIN
  IF EXISTS (SELECT FROM information_schema.columns WHERE table_schema='public'
             AND table_name='user_roles' AND column_name='area_id') THEN
    EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,org_unit_id,leader_type,area_id,created_at) VALUES (1,''LEADER'',''ORG_UNIT'',1,''AREA'',1,now())';
  ELSE
    INSERT INTO user_roles(user_id,role,scope_type,org_unit_id,leader_type,created_at)
    VALUES (1,'LEADER','ORG_UNIT',1,'AREA',now());
  END IF;
END $leader$;
INSERT INTO user_roles(user_id,role,scope_type,viewer_target_role,created_at)
VALUES (1,'VIEWER','ALL','ASSIGNEE',now()), (1,'VIEWER','ALL','LEADER',now()),
       (1,'VIEWER','ALL','ADMIN',now());
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    EXECUTE 'INSERT INTO courses(business_id,org_unit_id,external_key,name,start_date,end_date,length_type,created_at,updated_at) SELECT 999,org_unit_id,external_key,name,start_date,end_date,length_type,now(),now() FROM courses WHERE id=1';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23505' OR observed_constraint IS DISTINCT FROM 'uq_courses_external_key' THEN
    RAISE EXCEPTION 'V2 cross_business_course: expected 23505/uq_courses_external_key, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,org_unit_id,created_at) VALUES (1,''LEADER'',''ORG_UNIT'',1,now())';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23514' OR observed_constraint IS DISTINCT FROM 'chk_role_leader_type' THEN
    RAISE EXCEPTION 'V2 leader_required: expected 23514/chk_role_leader_type, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,org_unit_id,leader_type,created_at) VALUES (1,''LEADER'',''ORG_UNIT'',1,''INVALID'',now())';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23514' OR observed_constraint IS DISTINCT FROM 'chk_role_leader_type' THEN
    RAISE EXCEPTION 'V2 leader_invalid: expected 23514/chk_role_leader_type, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,leader_type,created_at) VALUES (1,''ADMIN'',''ALL'',''AREA'',now())';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23514' OR observed_constraint IS DISTINCT FROM 'chk_role_leader_type' THEN
    RAISE EXCEPTION 'V2 nonleader_type: expected 23514/chk_role_leader_type, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,created_at) VALUES (1,''VIEWER'',''ALL'',now())';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23514' OR observed_constraint IS DISTINCT FROM 'chk_role_viewer_target' THEN
    RAISE EXCEPTION 'V2 viewer_required: expected 23514/chk_role_viewer_target, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,viewer_target_role,created_at) VALUES (1,''VIEWER'',''ALL'',''INVALID'',now())';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23514' OR observed_constraint IS DISTINCT FROM 'chk_role_viewer_target' THEN
    RAISE EXCEPTION 'V2 viewer_invalid: expected 23514/chk_role_viewer_target, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,viewer_target_role,created_at) VALUES (1,''ADMIN'',''ALL'',''ADMIN'',now())';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23514' OR observed_constraint IS DISTINCT FROM 'chk_role_viewer_target' THEN
    RAISE EXCEPTION 'V2 nonviewer_target: expected 23514/chk_role_viewer_target, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,created_at) VALUES (1,''ADMIN'',''ALL'',now())';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23505' OR observed_constraint IS DISTINCT FROM 'uq_user_roles_assignment' THEN
    RAISE EXCEPTION 'V2 nulls_not_distinct: expected 23505/uq_user_roles_assignment, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    IF EXISTS (SELECT FROM information_schema.columns WHERE table_schema='public'
               AND table_name='user_roles' AND column_name='area_id') THEN
      EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,org_unit_id,leader_type,area_id,created_at) VALUES (1,''LEADER'',''ORG_UNIT'',1,''AREA'',1,now())';
    ELSE
      EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,org_unit_id,leader_type,created_at) VALUES (1,''LEADER'',''ORG_UNIT'',1,''AREA'',now())';
    END IF;
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23505' OR observed_constraint IS DISTINCT FROM 'uq_user_roles_assignment' THEN
    RAISE EXCEPTION 'V2 duplicate_leader: expected 23505/uq_user_roles_assignment, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    EXECUTE 'INSERT INTO user_roles(user_id,role,scope_type,viewer_target_role,created_at) VALUES (1,''VIEWER'',''ALL'',''ADMIN'',now())';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23505' OR observed_constraint IS DISTINCT FROM 'uq_user_roles_assignment' THEN
    RAISE EXCEPTION 'V2 duplicate_viewer: expected 23505/uq_user_roles_assignment, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
DO $probe$
DECLARE observed_state text; observed_constraint text;
BEGIN
  BEGIN
    EXECUTE 'INSERT INTO seed_records(table_name,row_id) VALUES (''courses'',1)';
  EXCEPTION WHEN OTHERS THEN
    GET STACKED DIAGNOSTICS observed_state = RETURNED_SQLSTATE,
                            observed_constraint = CONSTRAINT_NAME;
  END;
  IF observed_state IS DISTINCT FROM '23505' OR observed_constraint IS DISTINCT FROM 'seed_records_pkey' THEN
    RAISE EXCEPTION 'V2 seed_record_duplicate: expected 23505/seed_records_pkey, got %/%',
                    coalesce(observed_state,'success'),coalesce(observed_constraint,'none');
  END IF;
END $probe$;
ROLLBACK;

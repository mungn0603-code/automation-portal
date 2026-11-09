-- Synthetic fixture: only a fresh isolated test database, never development.
BEGIN;
DO $$ BEGIN
  IF current_database() <> 'automation_portal_flyway_test' THEN
    RAISE EXCEPTION 'Fixture requires isolated automation_portal_flyway_test';
  END IF;
END $$;
-- 롤백된 JPA 테스트도 identity를 소비한다. 비어 있는 격리 DB에서만 fixture ID를 초기화한다.
DO $identity$
DECLARE item record; occupied boolean;
BEGIN
  FOR item IN
    SELECT table_name, column_name FROM information_schema.columns
    WHERE table_schema = 'public' AND is_identity = 'YES'
  LOOP
    EXECUTE format('SELECT EXISTS (SELECT 1 FROM public.%I)', item.table_name) INTO occupied;
    IF occupied THEN
      RAISE EXCEPTION 'Fixture identity reset requires empty table: %', item.table_name;
    END IF;
    EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I RESTART WITH 1',
                   item.table_name, item.column_name);
  END LOOP;
END $identity$;
INSERT INTO businesses (name) VALUES ('infra-test-business');
INSERT INTO areas (code, name) VALUES ('INFRA', '인프라 검증');
-- V2 removed code. Only the V1 legacy branch resolves that column dynamically.
DO $$ BEGIN
  IF EXISTS (SELECT FROM information_schema.columns
             WHERE table_schema='public' AND table_name='org_units' AND column_name='code') THEN
    EXECUTE 'INSERT INTO org_units (code,name) VALUES ($1,$2)' USING 'INFRA','테스트 조직';
  ELSE
    INSERT INTO org_units (name) VALUES ('테스트 조직');
  END IF;
END $$;
INSERT INTO document_types (name) VALUES ('테스트 문서');
INSERT INTO users (org_unit_id, email, name, status, created_at, updated_at)
VALUES (1, 'infra-test@example.invalid', '백업 검증 사용자', 'ACTIVE', now(), now());
INSERT INTO user_areas VALUES (1, 1);
INSERT INTO user_roles (user_id, role, scope_type, created_at)
VALUES (1, 'ADMIN', 'ALL', now());
INSERT INTO courses (business_id, org_unit_id, external_key, name, start_date,
  end_date, length_type, created_at, updated_at)
VALUES (1, 1, 'INFRA-001', '테스트 과정', '2026-10-01', '2026-11-30', 'LONG', now(), now());
INSERT INTO course_assignees (course_id, area_id, user_id, created_at)
VALUES (1, 1, 1, now());
INSERT INTO task_templates (business_id, area_id, template_key, title,
  reference_type, default_offset_days, created_at, updated_at)
VALUES (1, 1, 'INFRA-TASK', '백업 검증 업무', 'COURSE_START', -1, now(), now());
INSERT INTO tasks (business_id, course_id, template_id, area_id, template_revision,
  title_snapshot, reference_type_snapshot, offset_days_snapshot,
  requires_review_snapshot, raw_due_date, due_date, shift_reason, created_at, updated_at)
VALUES (1, 1, 1, 1, 1, '백업 검증 업무', 'COURSE_START', -1, true,
  '2026-09-30', '2026-09-29', '테스트 조정 사유', now(), now());
INSERT INTO task_action_logs (task_id, actor_id, actor_role, action, memo,
  task_snapshot, request_id, created_at)
VALUES (1, 1, 'ADMIN', 'COMPLETE', E'완료 메모\n-- COPY 데이터 보존 확인',
  '{"title":"백업 검증 업무","completed":true}',
  '00000000-0000-4000-8000-000000000001', now());
INSERT INTO task_action_logs (task_id, actor_id, actor_role, target_action_log_id,
  action, memo, created_at)
VALUES (1, 1, 'ADMIN', 1, 'CANCEL_COMPLETION', '완료 취소 이력 보존', now());
INSERT INTO holidays (holiday_date, name, source)
VALUES ('2026-09-30', '격리 테스트 휴일', 'MANUAL');
INSERT INTO audit_logs (actor_id, action, target_type, target_id, before_data,
  after_data, created_at)
VALUES (1, 'INFRA_TEST', 'TASK', 1, '{"status":"DONE"}', '{"status":"TODO"}', now());
INSERT INTO task_issues (task_id, issue_type, detected_schedule_revision,
  detected_template_revision, details, created_at)
VALUES (1, 'SCHEDULE_MISMATCH', 1, 1, '{"note":"테스트 이슈"}', now());
DO $$ BEGIN
  IF to_regclass('public.seed_records') IS NOT NULL THEN
    EXECUTE 'INSERT INTO public.seed_records(table_name,row_id) VALUES
             (''courses'',1),(''tasks'',1),(''users'',1)';
  END IF;
END $$;
COMMIT;

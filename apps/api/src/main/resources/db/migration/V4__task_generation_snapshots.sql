-- 기존 행의 당시 상세는 복원할 수 없으므로 null로 유지한다.
-- 신규 생성부터 템플릿의 동시 수정 버전과 날짜별 영업일 보정 결과를 보존한다.
ALTER TABLE tasks
    ADD COLUMN template_version bigint,
    ADD COLUMN deadline_adjustment jsonb;

ALTER TABLE tasks ADD CONSTRAINT chk_task_template_version
    CHECK (template_version IS NULL OR template_version >= 0);
ALTER TABLE tasks ADD CONSTRAINT chk_task_deadline_adjustment
    CHECK (deadline_adjustment IS NULL OR jsonb_typeof(deadline_adjustment) = 'object');

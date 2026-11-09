-- 템플릿 변경 시 version으로 충돌 검사
ALTER TABLE task_templates ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE task_templates ADD CONSTRAINT chk_template_version CHECK (version >= 0);

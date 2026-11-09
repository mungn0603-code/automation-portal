-- 기존 시드 이력은 요청 버전 정보가 없으므로 null 유지.
ALTER TABLE task_action_logs ADD COLUMN request_version bigint;
ALTER TABLE task_action_logs ADD CONSTRAINT chk_action_request_version
    CHECK (request_version IS NULL OR request_version >= 0);

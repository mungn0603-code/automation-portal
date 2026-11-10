-- 기존 취소 이력에는 원인 정보가 없으므로 null을 유지한다.
ALTER TABLE task_action_logs ADD COLUMN caused_by_action_log_id bigint;
ALTER TABLE task_action_logs ADD CONSTRAINT fk_action_cancellation_cause
    FOREIGN KEY (task_id, caused_by_action_log_id) REFERENCES task_action_logs (task_id, id);
ALTER TABLE task_action_logs ADD CONSTRAINT chk_action_cancellation_cause
    CHECK (caused_by_action_log_id IS NULL OR
        (action = 'CANCEL_REVIEW' AND caused_by_action_log_id <> id));
CREATE INDEX idx_action_cancellation_cause ON task_action_logs (caused_by_action_log_id)
    WHERE caused_by_action_log_id IS NOT NULL;

ALTER TABLE question_logs
    ADD COLUMN handled_by bigint REFERENCES users(id),
    ADD COLUMN handled_at timestamptz,
    ADD CONSTRAINT chk_question_handling CHECK (
        (handled_by IS NULL AND handled_at IS NULL)
        OR (status = 'no_answer' AND handled_by IS NOT NULL AND handled_at IS NOT NULL)
    );

CREATE INDEX idx_question_logs_unhandled
    ON question_logs (created_at DESC, id DESC)
    WHERE status = 'no_answer' AND handled_at IS NULL;

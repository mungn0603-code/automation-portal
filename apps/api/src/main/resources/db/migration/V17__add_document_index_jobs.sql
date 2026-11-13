-- 외부 색인·삭제 작업을 원본과 분리해 재시작 뒤 복구하고 만료 실행의 결과를 차단한다.
ALTER TABLE documents
    ADD COLUMN index_generation bigint NOT NULL DEFAULT 1 CHECK (index_generation >= 1),
    ADD COLUMN index_attempts int NOT NULL DEFAULT 0 CHECK (index_attempts >= 0),
    ADD COLUMN index_next_attempt_at timestamptz DEFAULT now(),
    ADD COLUMN cleanup_completed_at timestamptz,
    ADD COLUMN index_token uuid,
    ADD COLUMN index_lease_until timestamptz,
    ADD CONSTRAINT chk_document_index_lease CHECK (
        (index_token IS NULL AND index_lease_until IS NULL)
        OR (index_token IS NOT NULL AND index_lease_until IS NOT NULL)
    );
CREATE INDEX idx_documents_pending_index ON documents (index_next_attempt_at, id)
    WHERE index_next_attempt_at IS NOT NULL;

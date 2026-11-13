-- 원본 판과 별도로 NLP 반영·복구 상태를 보존한다. 외부 호출 중에는 DB 잠금을 유지하지 않는다.
ALTER TABLE nlp_knowledge_state
    ADD COLUMN sync_status varchar(20) NOT NULL DEFAULT 'PENDING',
    ADD COLUMN nlp_revision bigint,
    ADD COLUMN sync_attempts int NOT NULL DEFAULT 0,
    ADD COLUMN sync_error varchar(40),
    ADD COLUMN sync_checked_at timestamptz,
    ADD COLUMN sync_next_attempt_at timestamptz NOT NULL DEFAULT now(),
    ADD COLUMN sync_token uuid,
    ADD COLUMN sync_lease_until timestamptz,
    ADD CONSTRAINT chk_nlp_sync_status CHECK (
        sync_status IN ('PENDING', 'SYNCING', 'SYNCED', 'RETRYING', 'FAILED')
    ),
    ADD CONSTRAINT chk_nlp_sync_revision CHECK (nlp_revision IS NULL OR nlp_revision >= 1),
    ADD CONSTRAINT chk_nlp_sync_attempts CHECK (sync_attempts >= 0),
    ADD CONSTRAINT chk_nlp_sync_lease CHECK (
        (sync_token IS NULL AND sync_lease_until IS NULL)
        OR (sync_token IS NOT NULL AND sync_lease_until IS NOT NULL)
    );

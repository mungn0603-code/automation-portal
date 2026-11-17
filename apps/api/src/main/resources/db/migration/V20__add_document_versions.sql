-- 문서 ID는 유지하면서 내용 판별 원본과 등록 정보를 보존한다.
CREATE TABLE document_versions (
    document_id bigint NOT NULL REFERENCES documents(id),
    content_revision int NOT NULL,
    source_type varchar(20) NOT NULL,
    storage_key text,
    original_filename text,
    external_url text,
    effective_date date,
    file_size_bytes bigint,
    page_count int,
    created_by bigint NOT NULL REFERENCES users(id),
    created_at timestamptz NOT NULL,
    PRIMARY KEY (document_id, content_revision),
    CONSTRAINT chk_document_version_revision CHECK (content_revision >= 1),
    CONSTRAINT chk_document_version_size CHECK (file_size_bytes >= 0),
    CONSTRAINT chk_document_version_pages CHECK (page_count >= 1),
    CONSTRAINT chk_document_version_source CHECK (
        (source_type = 'FILE' AND storage_key IS NOT NULL AND length(btrim(storage_key)) > 0
            AND original_filename IS NOT NULL AND length(btrim(original_filename)) > 0
            AND external_url IS NULL)
        OR (source_type = 'LINK' AND external_url IS NOT NULL AND external_url ~ '^https?://'
            AND storage_key IS NULL AND original_filename IS NULL
            AND file_size_bytes IS NULL AND page_count IS NULL)
    )
);

-- 이미 삭제·파일 정리된 문서는 열람 가능한 버전으로 이관하지 않는다.
INSERT INTO document_versions (document_id, content_revision, source_type, storage_key, original_filename,
    external_url, effective_date, file_size_bytes, page_count, created_by, created_at)
SELECT id, content_revision, source_type, storage_key, original_filename,
    external_url, effective_date, file_size_bytes, page_count, created_by, updated_at
FROM documents
WHERE deleted_at IS NULL;

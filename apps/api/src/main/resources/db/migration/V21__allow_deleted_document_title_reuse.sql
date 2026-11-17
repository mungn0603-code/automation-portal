-- 삭제 메타데이터·참조는 유지하면서 미삭제 문서 사이에서만 제목을 고유하게 제한한다.
ALTER TABLE documents DROP CONSTRAINT documents_title_key;
CREATE UNIQUE INDEX idx_documents_active_title ON documents (title) WHERE deleted_at IS NULL;

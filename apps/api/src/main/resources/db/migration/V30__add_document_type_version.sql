-- 문서 종류 설정의 동시 변경을 검사하며 기존 문서 연결·표시 설정은 유지한다.
ALTER TABLE document_types ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE document_types ADD CONSTRAINT chk_document_type_version CHECK (version >= 0);

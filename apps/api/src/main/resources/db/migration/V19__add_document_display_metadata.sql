-- 기존 문서의 미수집 값은 null로 유지하고 이후 등록·색인에서 실제 값을 저장한다.
ALTER TABLE documents
    ADD COLUMN file_size_bytes bigint CHECK (file_size_bytes >= 0),
    ADD COLUMN page_count int CHECK (page_count >= 1);

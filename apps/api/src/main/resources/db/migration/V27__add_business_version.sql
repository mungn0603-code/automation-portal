-- 사업 목록의 동시 변경을 검사하며 기존 사업 ID와 참조는 유지한다.
ALTER TABLE businesses ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE businesses ADD CONSTRAINT chk_business_version CHECK (version >= 0);

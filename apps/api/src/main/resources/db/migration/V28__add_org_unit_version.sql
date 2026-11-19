-- 조직 단위 설정의 동시 변경을 검사하며 기존 ID·소속·폐쇄 상태는 유지한다.
ALTER TABLE org_units ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE org_units ADD CONSTRAINT chk_org_unit_version CHECK (version >= 0);

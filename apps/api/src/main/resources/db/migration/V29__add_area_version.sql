-- 영역 설정의 동시 변경을 검사하며 기존 코드·배정·열람 설정은 유지한다.
ALTER TABLE areas ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE areas ADD CONSTRAINT chk_area_version CHECK (version >= 0);

-- 기존 공휴일과 휴무일에 관리자 수정 시 사용할 동시 변경 버전을 부여한다.
ALTER TABLE holidays ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE holidays ADD CONSTRAINT chk_holiday_version CHECK (version >= 0);

-- 사용자 승인·설정 변경의 오래된 요청을 판별한다.
ALTER TABLE users ADD COLUMN version bigint NOT NULL DEFAULT 0;
ALTER TABLE users ADD CONSTRAINT chk_user_version CHECK (version >= 0);

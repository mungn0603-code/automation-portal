-- 이름 변경의 동시 수정을 감지하고 기존 참조를 유지한 채 태그 선택을 중지한다.
ALTER TABLE tags
    ADD COLUMN is_active boolean NOT NULL DEFAULT true,
    ADD COLUMN version bigint NOT NULL DEFAULT 0;

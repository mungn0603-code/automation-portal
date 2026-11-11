-- 기본은 삭제 안 함이며 질문 기록의 보관 설정을 한 행으로 관리한다.
CREATE TABLE question_retention_settings (
    id smallint PRIMARY KEY CHECK (id = 1),
    retention_days int CHECK (retention_days IS NULL OR retention_days > 0),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    updated_by bigint REFERENCES users(id),
    updated_at timestamptz NOT NULL
);

INSERT INTO question_retention_settings (id, retention_days, version, updated_at)
VALUES (1, NULL, 0, now());

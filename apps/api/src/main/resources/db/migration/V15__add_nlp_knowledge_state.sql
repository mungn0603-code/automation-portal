-- Spring이 관리하는 전체 NLP 지식의 판 번호. NLP 반영 여부와는 별도다.
CREATE TABLE nlp_knowledge_state (
    id smallint PRIMARY KEY CHECK (id = 1),
    revision bigint NOT NULL CHECK (revision >= 1),
    updated_at timestamptz NOT NULL
);

INSERT INTO nlp_knowledge_state (id, revision, updated_at)
VALUES (1, 1, now());

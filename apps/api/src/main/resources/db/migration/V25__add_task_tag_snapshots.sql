-- 완료 당시 이름을 보존하도록 템플릿 연결과 업무의 태그 스냅샷을 분리한다.
CREATE TABLE task_tags (
    task_id bigint NOT NULL REFERENCES tasks(id),
    tag_id bigint NOT NULL REFERENCES tags(id),
    tag_name varchar(50) NOT NULL,
    PRIMARY KEY (task_id, tag_id)
);

CREATE INDEX idx_task_tags_tag ON task_tags (tag_id, task_id);

-- 태그는 소속 사업을 검증한 뒤 템플릿에 연결하며 이름 변경·삭제는 지원하지 않는다.
CREATE TABLE task_template_tags (
    template_id bigint NOT NULL REFERENCES task_templates(id),
    tag_id bigint NOT NULL REFERENCES tags(id),
    PRIMARY KEY (template_id, tag_id)
);

CREATE INDEX idx_task_template_tags_tag ON task_template_tags (tag_id, template_id);

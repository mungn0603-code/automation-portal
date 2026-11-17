-- 템플릿 현재 연결과 할 일의 당시 연결을 분리해 완료 이력을 보존한다.
CREATE TABLE task_template_documents (
    template_id bigint NOT NULL REFERENCES task_templates(id),
    document_id bigint NOT NULL REFERENCES documents(id),
    PRIMARY KEY (template_id, document_id)
);

CREATE INDEX idx_task_template_documents_document
    ON task_template_documents (document_id, template_id);

CREATE TABLE task_documents (
    task_id bigint NOT NULL REFERENCES tasks(id),
    document_id bigint NOT NULL REFERENCES documents(id),
    PRIMARY KEY (task_id, document_id)
);

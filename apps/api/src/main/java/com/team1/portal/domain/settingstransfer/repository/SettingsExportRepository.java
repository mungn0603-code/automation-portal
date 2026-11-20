package com.team1.portal.domain.settingstransfer.repository;

import com.team1.portal.domain.settingstransfer.dto.SettingsExport.DocumentReference;
import com.team1.portal.domain.settingstransfer.dto.SettingsExport.Intent;
import com.team1.portal.domain.settingstransfer.dto.SettingsExport.Qa;
import com.team1.portal.domain.settingstransfer.dto.SettingsExport.Template;
import com.team1.portal.domain.template.entity.ReferenceType;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class SettingsExportRepository {
    private final JdbcTemplate jdbc;

    // 사업명·영역 코드·태그명·문서 제목을 사용해 설정 이관용 템플릿을 읽는다.
    public List<Template> findTemplates() {
        return jdbc.query("""
                SELECT b.name AS business_name, a.code AS area_code, t.template_key, t.title, t.phase,
                       t.reference_type, t.default_offset_days, t.long_offset_days, t.short_offset_days,
                       t.performer, t.system_name, t.display_text, t.requires_review, t.sort_order, t.is_active,
                       ARRAY(SELECT g.name FROM task_template_tags tg
                             JOIN tags g ON g.id = tg.tag_id
                             WHERE tg.template_id = t.id ORDER BY g.name) AS tag_names,
                       ARRAY(SELECT d.title FROM task_template_documents td
                             JOIN documents d ON d.id = td.document_id
                             WHERE td.template_id = t.id AND d.deleted_at IS NULL
                             ORDER BY d.title) AS document_titles
                FROM task_templates t
                JOIN businesses b ON b.id = t.business_id
                JOIN areas a ON a.id = t.area_id
                ORDER BY b.name, t.template_key
                """, (row, index) -> template(row));
    }

    // 의도와 예시 질문을 공개 사업 이름 및 대상의 이관 키와 함께 읽는다.
    public List<Intent> findIntents() {
        return jdbc.query("""
                SELECT i.intent_key, i.name, i.business_scope, i.target_type, i.screen_path, i.is_active,
                       q.qa_key, d.title AS document_title, d.deleted_at AS document_deleted_at,
                       ARRAY(SELECT b.name FROM nlp_intent_businesses ib
                             JOIN businesses b ON b.id = ib.business_id
                             WHERE ib.intent_id = i.id ORDER BY b.name) AS business_names,
                       ARRAY(SELECT e.example FROM nlp_intent_examples e
                             WHERE e.intent_id = i.id ORDER BY e.id) AS example_questions
                FROM nlp_intents i
                LEFT JOIN qa_entries q ON q.id = i.qa_id
                LEFT JOIN documents d ON d.id = i.document_id
                ORDER BY i.intent_key
                """, (row, index) -> new Intent(
                row.getString("intent_key"),
                row.getString("name"),
                row.getString("business_scope"),
                names(row, "business_names"),
                row.getString("target_type"),
                row.getString("qa_key"),
                documentReference(row),
                row.getString("screen_path"),
                row.getBoolean("is_active"),
                names(row, "example_questions")
        ));
    }

    // Q&A 원문과 출처, 공개 범위를 환경별 ID 없이 읽는다.
    public List<Qa> findQa() {
        return jdbc.query("""
                SELECT q.qa_key, q.question, q.answer, q.business_scope, q.source_page, q.is_active,
                       d.title AS document_title, d.deleted_at AS document_deleted_at,
                       ARRAY(SELECT b.name FROM qa_businesses qb
                             JOIN businesses b ON b.id = qb.business_id
                             WHERE qb.qa_id = q.id ORDER BY b.name) AS business_names
                FROM qa_entries q
                LEFT JOIN documents d ON d.id = q.source_document_id
                ORDER BY q.qa_key
                """, (row, index) -> new Qa(
                row.getString("qa_key"),
                row.getString("question"),
                row.getString("answer"),
                row.getString("business_scope"),
                names(row, "business_names"),
                documentReference(row),
                row.getObject("source_page", Integer.class),
                row.getBoolean("is_active")
        ));
    }

    // 같은 제목으로 다시 등록한 문서와 구분할 수 있도록 원래 문서의 삭제 여부를 보존한다.
    private DocumentReference documentReference(ResultSet row) throws SQLException {
        String title = row.getString("document_title");
        return title == null ? null : new DocumentReference(
                title, row.getTimestamp("document_deleted_at") != null
        );
    }

    // ID·변경 버전·운영 이력을 제외한 설정 필드만 파일에 담는다.
    private Template template(ResultSet row) throws SQLException {
        return new Template(
                row.getString("business_name"),
                row.getString("area_code"),
                row.getString("template_key"),
                row.getString("title"),
                row.getString("phase"),
                ReferenceType.valueOf(row.getString("reference_type")),
                row.getObject("default_offset_days", Integer.class),
                row.getObject("long_offset_days", Integer.class),
                row.getObject("short_offset_days", Integer.class),
                row.getString("performer"),
                row.getString("system_name"),
                row.getString("display_text"),
                row.getBoolean("requires_review"),
                row.getInt("sort_order"),
                row.getBoolean("is_active"),
                names(row, "tag_names"),
                names(row, "document_titles")
        );
    }

    // PostgreSQL 문자열 배열을 설정 파일의 JSON 배열로 변환한다.
    private List<String> names(ResultSet row, String column) throws SQLException {
        var values = row.getArray(column);
        try {
            return List.of((String[]) values.getArray());
        } finally {
            values.free();
        }
    }
}

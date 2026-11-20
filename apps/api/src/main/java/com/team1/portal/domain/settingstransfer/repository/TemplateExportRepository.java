package com.team1.portal.domain.settingstransfer.repository;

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
public class TemplateExportRepository {
    private final JdbcTemplate jdbc;

    // 사업명·영역 코드·태그명·문서 제목을 사용해 설정 이관용 템플릿을 읽는다.
    public List<Template> findAll() {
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

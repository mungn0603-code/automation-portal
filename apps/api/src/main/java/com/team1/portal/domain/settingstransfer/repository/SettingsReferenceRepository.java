package com.team1.portal.domain.settingstransfer.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class SettingsReferenceRepository {
    private final JdbcTemplate jdbc;

    // 선택한 사업에 태그가 등록돼 있는지 확인한다.
    public boolean hasTag(String business, String tag) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM tags t JOIN businesses b ON b.id = t.business_id
                               WHERE b.name = ? AND t.name = ?)
                """, Boolean.class, business, tag));
    }

    // 전체 공개 또는 지정 사업에 공개된 현재 문서가 대상 환경에 있는지 확인한다.
    public boolean hasDocument(String title, String business) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM documents d
                    WHERE d.title = ? AND d.deleted_at IS NULL
                      AND (CAST(? AS varchar) IS NULL OR d.business_scope = 'ALL' OR EXISTS (
                          SELECT 1 FROM document_businesses db JOIN businesses b ON b.id = db.business_id
                          WHERE db.document_id = d.id AND b.name = ?
                      ))
                )
                """, Boolean.class, title, business, business));
    }

    // 의도가 참조하는 Q&A 키가 대상 환경에 등록돼 있는지 확인한다.
    public boolean hasQa(String key) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM qa_entries WHERE qa_key = ?)", Boolean.class, key
        ));
    }
}

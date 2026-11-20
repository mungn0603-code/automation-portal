package com.team1.portal.domain.settingstransfer.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class SettingsReferenceRepository {
    private final JdbcTemplate jdbc;

    // 선택한 사업의 태그가 등록돼 있는지 확인한다.
    public boolean hasTag(String business, String tag) {
        return findTagId(business, tag).isPresent();
    }

    // 이관 키에 대응하는 태그의 현재 ID를 반환한다.
    public Optional<String> findTagId(String business, String tag) {
        return jdbc.query("""
                SELECT t.id FROM tags t JOIN businesses b ON b.id = t.business_id
                WHERE b.name = ? AND t.name = ?
                """, (row, index) -> row.getString("id"), business, tag).stream().findFirst();
    }

    // 전체 공개 또는 지정 사업에 공개된 현재 문서를 확인한다.
    public boolean hasDocument(String title, String business) {
        return findDocumentId(title, business).isPresent();
    }

    // 이관 키에 대응하는 미삭제 문서의 현재 ID를 반환한다.
    public Optional<String> findDocumentId(String title, String business) {
        return jdbc.query("""
                SELECT d.id FROM documents d
                WHERE d.title = ? AND d.deleted_at IS NULL
                  AND (CAST(? AS varchar) IS NULL OR d.business_scope = 'ALL' OR EXISTS (
                      SELECT 1 FROM document_businesses db JOIN businesses b ON b.id = db.business_id
                      WHERE db.document_id = d.id AND b.name = ?
                  ))
                """, (row, index) -> row.getString("id"), title, business, business).stream().findFirst();
    }

    // 의도가 참조하는 Q&A 키가 대상 환경에 등록돼 있는지 확인한다.
    public boolean hasQa(String key) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM qa_entries WHERE qa_key = ?)", Boolean.class, key
        ));
    }
}

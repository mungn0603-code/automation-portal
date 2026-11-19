package com.team1.portal.domain.document.repository;

import com.team1.portal.domain.document.dto.DocumentTypeResponse.DocumentTypeInfo;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class DocumentTypeRepository {
    private final JdbcTemplate jdbc;

    private static final String SELECT = """
            SELECT t.id, t.name, t.sort_order, t.is_active, t.version,
                (SELECT count(*) FROM documents d WHERE d.document_type_id = t.id) AS document_count
            FROM document_types t
            """;

    // 숨긴 종류와 삭제 표시 문서를 포함한 사용 현황을 같은 쿼리로 읽는다.
    public List<DocumentTypeInfo> list(String state) {
        String condition = switch (state) {
            case "active" -> " WHERE t.is_active = true";
            case "inactive" -> " WHERE t.is_active = false";
            default -> "";
        };
        return jdbc.query(SELECT + condition + " ORDER BY t.sort_order, t.id", mapper());
    }

    // 수정할 종류의 행을 잠가 버전 검사와 저장을 직렬화한다.
    public Optional<DocumentTypeInfo> findLocked(long id) {
        return jdbc.query(SELECT + " WHERE t.id = ? FOR UPDATE OF t", mapper(), id).stream().findFirst();
    }

    // 숨긴 종류도 이름을 예약하며 현재 대상의 이름은 제외한다.
    public boolean nameExists(String name, Long currentId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM document_types
                    WHERE name = ? AND (?::bigint IS NULL OR id <> ?))
                """, Boolean.class, name, currentId, currentId));
    }

    // 새 종류는 버전 0과 참조 없는 상태로 등록한다.
    public DocumentTypeInfo create(String name, int sortOrder, boolean active) {
        long id = jdbc.queryForObject("""
                INSERT INTO document_types (name, sort_order, is_active) VALUES (?, ?, ?) RETURNING id
                """, Long.class, name, sortOrder, active);
        return new DocumentTypeInfo(Long.toString(id), name, sortOrder, active, 0, 0, false);
    }

    // 실제 변경에만 버전을 한 번 올리고 종류 ID와 문서 연결은 유지한다.
    public boolean update(
            long id, // 변경 대상 종류
            long version, // 조회한 현재 버전
            String name, // 정규화한 표시 이름
            int sortOrder, // 목록 순서
            boolean active // 등록용 선택 목록 표시 여부
    ) {
        return jdbc.update("""
                UPDATE document_types SET name = ?, sort_order = ?, is_active = ?, version = version + 1
                WHERE id = ? AND version = ?
                """, name, sortOrder, active, id, version) == 1;
    }

    // 현재 버전이고 삭제 표시 문서를 포함한 참조가 없을 때만 제거한다.
    public boolean delete(long id, long version) {
        return jdbc.update("""
                DELETE FROM document_types t WHERE t.id = ? AND t.version = ?
                    AND NOT EXISTS (SELECT 1 FROM documents d WHERE d.document_type_id = t.id)
                """, id, version) == 1;
    }

    // 같은 시점의 설정과 전체 문서 참조 수를 응답 정보로 변환한다.
    private RowMapper<DocumentTypeInfo> mapper() {
        return (rs, row) -> new DocumentTypeInfo(
                rs.getString("id"), rs.getString("name"), rs.getInt("sort_order"),
                rs.getBoolean("is_active"), rs.getLong("version"),
                rs.getLong("document_count"), rs.getLong("document_count") > 0
        );
    }
}

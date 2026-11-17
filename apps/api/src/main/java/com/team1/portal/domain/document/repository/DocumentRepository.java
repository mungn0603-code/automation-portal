package com.team1.portal.domain.document.repository;

import com.team1.portal.domain.document.dto.DocumentCreateRequest;
import com.team1.portal.domain.document.dto.DocumentResponse;
import com.team1.portal.domain.document.storage.DocumentFileStorage.StoredFile;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class DocumentRepository {
    private final JdbcTemplate jdbc;

    // 비활성·없는 문서 종류를 새 문서에 연결하지 않는다.
    public boolean activeTypeExists(long id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM document_types WHERE id = ? AND is_active = true)", Boolean.class, id
        ));
    }

    // 삭제된 메타데이터도 제목 고유 제약의 대상에 포함한다.
    public boolean titleExists(String title) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM documents WHERE title = ?)", Boolean.class, title
        ));
    }

    // 파일 저장 키와 메타데이터·공개 사업을 호출자의 트랜잭션에서 함께 등록한다.
    public long create(
            DocumentCreateRequest request, // 제목·분류·공개 범위·시행일
            StoredFile file, // 저장이 끝난 PDF 키와 표시용 파일명
            List<Long> businessIds, // 검증·정렬한 공개 사업 ID
            long actorId, // 실제 등록 관리자 ID
            Instant now // 서버 등록 시각
    ) {
        long id = jdbc.queryForObject("""
                INSERT INTO documents (title, document_type_id, business_scope, effective_date,
                    source_type, storage_key, original_filename, index_status, file_size_bytes,
                    created_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'FILE', ?, ?, 'PENDING', ?, ?, ?, ?) RETURNING id
                """, Long.class, request.title(), Long.parseLong(request.documentTypeId()), request.businessScope(),
                request.effectiveDate(), file.key(), file.originalFilename(), file.size(), actorId,
                Timestamp.from(now), Timestamp.from(now));
        for (long businessId : businessIds) {
            jdbc.update("INSERT INTO document_businesses (document_id, business_id) VALUES (?, ?)", id, businessId);
        }
        return id;
    }

    // 외부 링크는 원본 파일 없이 등록하고 공개 사업 연결을 같은 트랜잭션에 저장한다.
    public long createLink(
            DocumentCreateRequest request, // 제목·종류·공개 범위·시행일
            String externalUrl, // 검증된 HTTP(S) 외부 주소
            List<Long> businessIds, // 검증·정렬한 공개 사업 ID
            long actorId, // 실제 등록 관리자 ID
            Instant now // 서버 등록 시각
    ) {
        long id = jdbc.queryForObject("""
                INSERT INTO documents (title, document_type_id, business_scope, effective_date,
                    source_type, external_url, index_status, created_by, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'LINK', ?, 'READY', ?, ?, ?) RETURNING id
                """, Long.class, request.title(), Long.parseLong(request.documentTypeId()), request.businessScope(),
                request.effectiveDate(), externalUrl, actorId, Timestamp.from(now), Timestamp.from(now));
        for (long businessId : businessIds) {
            jdbc.update("INSERT INTO document_businesses (document_id, business_id) VALUES (?, ?)", id, businessId);
        }
        return id;
    }

    private static final String COLUMNS = """
            d.*, t.name AS type_name, (SELECT u.name FROM users u WHERE u.id = d.created_by) AS author_name,
            ARRAY(SELECT b.business_id FROM document_businesses b WHERE b.document_id = d.id
                ORDER BY b.business_id) AS business_ids
            """;
    private static final String VISIBLE = """
            d.deleted_at IS NULL AND (
                (d.business_scope = 'ALL' AND NOT EXISTS (
                    SELECT 1 FROM document_businesses b WHERE b.document_id = d.id
                )) OR (d.business_scope = 'SELECTED' AND EXISTS (
                    SELECT 1 FROM document_businesses b WHERE b.document_id = d.id AND b.business_id = ?
                ))
            )
            """;

    // 등록 화면에서 선택할 활성 문서 종류를 반환한다.
    public List<DocumentResponse.Type> types() {
        return jdbc.query("SELECT id, name FROM document_types WHERE is_active = true ORDER BY sort_order, id",
                (row, index) -> new DocumentResponse.Type(row.getString("id"), row.getString("name")));
    }

    // 사용자 공개 범위 또는 관리자 보관 상태 조건의 전체 건수를 센다.
    public long count(Long businessId, boolean deleted) {
        String condition = businessId == null ? "d.deleted_at IS " + (deleted ? "NOT NULL" : "NULL") : VISIBLE;
        Object[] params = businessId == null ? new Object[]{} : new Object[]{businessId};
        return jdbc.queryForObject("SELECT count(*) FROM documents d WHERE " + condition, Long.class, params);
    }

    // 같은 스냅샷에서 정렬된 문서 페이지를 읽고 저장 경로는 외부 응답에 포함하지 않는다.
    public List<Row> list(Long businessId, boolean deleted, int limit, int offset) {
        String condition = businessId == null ? "d.deleted_at IS " + (deleted ? "NOT NULL" : "NULL") : VISIBLE;
        Object[] params = businessId == null ? new Object[]{limit, offset} : new Object[]{businessId, limit, offset};
        return jdbc.query("SELECT " + COLUMNS + " FROM documents d JOIN document_types t ON t.id = d.document_type_id"
                + " WHERE " + condition + " ORDER BY d.id DESC LIMIT ? OFFSET ?", mapper(), params);
    }

    // 접근 조건을 적용해 문서를 찾으며 관리자 변경 요청은 행 잠금을 함께 획득한다.
    public Optional<Row> find(long id, Long businessId, boolean lock) {
        Object[] params = businessId == null ? new Object[]{id} : new Object[]{id, businessId};
        String scope = businessId == null ? "" : " AND " + VISIBLE;
        return jdbc.query("SELECT " + COLUMNS + " FROM documents d JOIN document_types t ON t.id = d.document_type_id"
                + " WHERE d.id = ?" + scope + (lock ? " FOR UPDATE OF d" : ""), mapper(), params).stream().findFirst();
    }

    // 즉시 검색·열람에서 제외하고 삭제 정리는 커밋 뒤 작업으로 남긴다.
    public void markDeleted(long id, Instant now) {
        jdbc.update("""
                UPDATE documents SET deleted_at = ?, updated_at = ?, content_revision = content_revision + 1,
                    index_status = 'PENDING', index_error = NULL, index_attempts = 0,
                    index_generation = index_generation + 1, cleanup_completed_at = NULL,
                    index_next_attempt_at = ? WHERE id = ?
                """, Timestamp.from(now), Timestamp.from(now), Timestamp.from(now), id);
    }

    // 같은 원본을 다시 색인하며 진행 중이던 실행의 완료 결과는 새 예약을 덮어쓰지 못한다.
    public void retry(long id, Instant now) {
        jdbc.update("""
                UPDATE documents SET index_status = 'PENDING', index_error = NULL, index_attempts = 0,
                    index_generation = index_generation + 1, cleanup_completed_at = NULL,
                    index_next_attempt_at = ? WHERE id = ?
                """, Timestamp.from(now), id);
    }

    // JDBC 문서 행과 외부에 공개할 메타데이터를 분리한다.
    private RowMapper<Row> mapper() {
        return (row, index) -> new Row(
                row.getLong("id"), row.getString("storage_key"), new DocumentResponse(
                row.getString("id"), row.getString("title"),
                row.getObject("page_count", Integer.class), row.getObject("file_size_bytes", Long.class),
                row.getTimestamp("updated_at").toInstant(),
                new DocumentResponse.Author(row.getString("created_by"), row.getString("author_name")),
                row.getString("document_type_id"),
                row.getString("type_name"), row.getObject("effective_date", java.time.LocalDate.class),
                row.getString("source_type"), row.getString("original_filename"), row.getString("external_url"),
                row.getString("business_scope"), Arrays.stream((Object[]) row.getArray("business_ids").getArray())
                        .map(Object::toString).toList(), row.getInt("content_revision"), row.getString("index_status"),
                row.getString("index_error"), row.getTimestamp("deleted_at") == null ? null
                        : row.getTimestamp("deleted_at").toInstant(),
                row.getTimestamp("deleted_at") != null && (row.getTimestamp("cleanup_completed_at") == null
                        || row.getString("index_error") != null)
        ));
    }

    public record Row(
            long id, // DB 문서 ID

            String storageKey, // 내부 파일 키, 응답에 포함하지 않음

            DocumentResponse metadata // 외부 공개용 문서 메타데이터
    ) {
    }
}

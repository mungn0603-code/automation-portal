package com.team1.portal.domain.document.repository;

import com.team1.portal.domain.document.dto.DocumentCreateRequest;
import com.team1.portal.domain.document.dto.DocumentResponse;
import com.team1.portal.domain.document.storage.DocumentFileStorage.StoredFile;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    // 미삭제 문서만 제목을 예약하며 삭제 이력은 새 등록을 막지 않는다.
    public boolean titleExists(String title) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM documents WHERE title = ? AND deleted_at IS NULL)", Boolean.class, title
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
        snapshotVersion(id, actorId, now);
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
        snapshotVersion(id, actorId, now);
        return id;
    }

    // 이미 보존된 판은 바꾸지 않고 현재 원본·등록 정보를 한 번만 기록한다.
    public void snapshotVersion(long id, long actorId, Instant at) {
        jdbc.update("""
                INSERT INTO document_versions (document_id, content_revision, source_type, storage_key,
                    original_filename, external_url, effective_date, file_size_bytes, page_count, created_by, created_at)
                SELECT id, content_revision, source_type, storage_key, original_filename, external_url,
                    effective_date, file_size_bytes, page_count, ?, ? FROM documents WHERE id = ?
                ON CONFLICT (document_id, content_revision) DO NOTHING
                """, actorId, Timestamp.from(at), id);
    }

    // 현재 파일만 새 판으로 전환하고 이전 실행권은 기존 완료·임대 만료 처리에 맡긴다.
    public void replaceFile(long id, StoredFile file, Instant now) {
        jdbc.update("""
                UPDATE documents SET storage_key = ?, original_filename = ?, file_size_bytes = ?, page_count = NULL,
                    content_revision = content_revision + 1, updated_at = ?, index_status = 'PENDING',
                    index_error = NULL, index_attempts = 0, index_generation = index_generation + 1,
                    cleanup_completed_at = NULL, index_next_attempt_at = ? WHERE id = ?
                """, file.key(), file.originalFilename(), file.size(), Timestamp.from(now), Timestamp.from(now), id);
    }

    // 과거 원본을 복사·삭제하지 않고 새 현재 판이 같은 파일과 당시 시행일을 참조하게 한다.
    public void restoreVersion(long id, int targetRevision, Instant now) {
        jdbc.update("""
                UPDATE documents d SET storage_key = v.storage_key, original_filename = v.original_filename,
                    file_size_bytes = v.file_size_bytes, page_count = NULL, effective_date = v.effective_date,
                    content_revision = d.content_revision + 1, updated_at = ?, index_status = 'PENDING',
                    index_error = NULL, index_attempts = 0, index_generation = d.index_generation + 1,
                    cleanup_completed_at = NULL, index_next_attempt_at = ?
                FROM document_versions v WHERE d.id = ? AND v.document_id = d.id AND v.content_revision = ?
                """, Timestamp.from(now), Timestamp.from(now), id, targetRevision);
    }

    // 마이그레이션 뒤 추가된 시드도 아직 보관하지 않은 현재 판을 조회할 수 있게 합친다.
    private static final String VERSIONS = """
            SELECT v.document_id, v.content_revision, v.source_type, v.storage_key, v.original_filename,
                v.external_url, v.effective_date, v.file_size_bytes, v.page_count, v.created_by, v.created_at,
                d.content_revision AS current_revision, u.name AS author_name
            FROM document_versions v JOIN documents d ON d.id = v.document_id
                JOIN users u ON u.id = v.created_by WHERE v.document_id = ?
            UNION ALL
            SELECT d.id, d.content_revision, d.source_type, d.storage_key, d.original_filename,
                d.external_url, d.effective_date, d.file_size_bytes, d.page_count,
                d.created_by, d.updated_at, d.content_revision AS current_revision, u.name AS author_name
            FROM documents d JOIN users u ON u.id = d.created_by
            WHERE d.id = ? AND NOT EXISTS (
                SELECT 1 FROM document_versions v WHERE v.document_id = d.id
                    AND v.content_revision = d.content_revision
            )
            """;

    // 보존된 판과 아직 보관하지 않은 현재 판의 총수를 센다.
    public long versionCount(long id) {
        return jdbc.queryForObject("SELECT count(*) FROM (" + VERSIONS + ") versions", Long.class, id, id);
    }

    // 저장 키는 내부 행에만 두고 내용 판 내림차순으로 페이지를 조회한다.
    public List<VersionRow> versions(long id, int limit, int offset) {
        return jdbc.query("SELECT * FROM (" + VERSIONS + ") versions ORDER BY content_revision DESC LIMIT ? OFFSET ?",
                versionMapper(), id, id, limit, offset);
    }

    // 현재 문서의 접근 권한을 확인한 호출자에게 지정한 내용 판만 반환한다.
    public Optional<VersionRow> version(long id, int revision) {
        return jdbc.query("SELECT * FROM (" + VERSIONS + ") versions WHERE content_revision = ?",
                versionMapper(), id, id, revision).stream().findFirst();
    }

    // 버전 메타데이터와 인증 파일 열람용 저장 키를 분리한다.
    private RowMapper<VersionRow> versionMapper() {
        return (row, index) -> new VersionRow(row.getString("storage_key"), new DocumentResponse.Version(
                row.getInt("content_revision"), row.getString("source_type"), row.getString("original_filename"),
                row.getString("external_url"), row.getObject("effective_date", java.time.LocalDate.class),
                row.getObject("file_size_bytes", Long.class), row.getObject("page_count", Integer.class),
                new DocumentResponse.Author(row.getString("created_by"), row.getString("author_name")),
                row.getTimestamp("created_at").toInstant(), row.getInt("content_revision") == row.getInt("current_revision")
        ));
    }

    public record VersionRow(
            String storageKey, // 인증 열람에만 사용하는 내부 파일 키

            DocumentResponse.Version metadata // 경로 없는 내용 판 정보
    ) {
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

    // 검색 전후에 활성 사업에 공개된 READY PDF의 색인 세대를 같은 조건으로 읽는다.
    public Map<String, Long> searchableGenerations(long businessId) {
        var generations = new LinkedHashMap<String, Long>();
        jdbc.query("""
                SELECT d.id, d.index_generation FROM documents d
                WHERE d.source_type = 'FILE' AND d.index_status = 'READY'
                  AND EXISTS (SELECT 1 FROM businesses b WHERE b.id = ? AND b.is_active = true)
                  AND
                """ + VISIBLE + " ORDER BY d.id", (RowCallbackHandler) row ->
                generations.put(row.getString("id"), row.getLong("index_generation")), businessId, businessId);
        return generations;
    }

    // 접근 조건을 적용해 문서를 찾으며 관리자 변경 요청은 행 잠금을 함께 획득한다.
    public Optional<Row> find(long id, Long businessId, boolean lock) {
        Object[] params = businessId == null ? new Object[]{id} : new Object[]{id, businessId};
        String scope = businessId == null ? "" : " AND " + VISIBLE;
        return jdbc.query("SELECT " + COLUMNS + " FROM documents d JOIN document_types t ON t.id = d.document_type_id"
                + " WHERE d.id = ?" + scope + (lock ? " FOR UPDATE OF d" : ""), mapper(), params).stream().findFirst();
    }

    // 선택 사업에서 현재 열람 가능한 문서 제목을 일괄 조회하고 연결 저장 시에는 문서 행을 공유 잠금한다.
    public Map<Long, String> visibleTitles(
            long businessId, // 현재 공개 범위를 검사할 사업
            List<Long> ids, // 일괄 조회할 문서 ID
            boolean lock // 새 연결 저장 시에는 문서 행 공유 잠금
    ) {
        return visibleTitles(businessId, ids, lock, true);
    }

    // 설정 이관에서는 비활성 사업도 기존 공개 범위 안에서 문서를 확인할 수 있다.
    public Map<Long, String> visibleTitles(
            long businessId,
            List<Long> ids,
            boolean lock,
            boolean requireActiveBusiness
    ) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        var parameters = new ArrayList<Object>(ids);
        if (requireActiveBusiness) {
            parameters.add(businessId);
        }
        parameters.add(businessId);
        String activeBusiness = requireActiveBusiness
                ? " AND EXISTS (SELECT 1 FROM businesses b WHERE b.id = ? AND b.is_active = true)"
                : "";
        var result = new LinkedHashMap<Long, String>();
        jdbc.query("SELECT d.id, d.title FROM documents d WHERE d.id IN (" + placeholders + ")"
                        + activeBusiness + " AND " + VISIBLE + " ORDER BY d.id" + (lock ? " FOR SHARE OF d" : ""),
                (RowCallbackHandler) row -> result.put(row.getLong("id"), row.getString("title")),
                parameters.toArray());
        return result;
    }

    // 활성 상태·공개 사업과 무관하게 이 문서를 출처로 참조하는 Q&A 전체를 센다.
    public long referencingQaCount(long id) {
        return jdbc.queryForObject("SELECT count(*) FROM qa_entries WHERE source_document_id = ?", Long.class, id);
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

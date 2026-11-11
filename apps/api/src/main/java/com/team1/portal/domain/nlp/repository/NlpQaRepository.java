package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.dto.NlpQaSaveRequest;
import com.team1.portal.domain.nlp.dto.NlpQaDetailResponse;
import com.team1.portal.domain.nlp.dto.NlpQaListResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class NlpQaRepository {
    private final NamedParameterJdbcTemplate jdbc;

    // 기존 Q&A 키와 정확히 일치하는 등록이 있는지 확인한다.
    public boolean keyExists(String key) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM qa_entries WHERE qa_key = :key)", Map.of("key", key), Boolean.class
        ));
    }

    // 현재 Q&A를 제외한 다른 행의 키 중복을 확인한다.
    public boolean keyExistsExcept(String key, long qaId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM qa_entries WHERE qa_key = :key AND id <> :id)
                """, Map.of("key", key, "id", qaId), Boolean.class));
    }

    // 지정 공개 사업이 모두 활성 상태인지 확인한다.
    public boolean businessesExist(List<Long> ids) {
        return ids.isEmpty() || jdbc.queryForObject(
                "SELECT count(*) FROM businesses WHERE id IN (:ids) AND is_active = true",
                Map.of("ids", ids), Long.class) == ids.size();
    }

    // 출처가 삭제되지 않은 문서인지 확인하며 색인 준비 여부는 제한하지 않는다.
    public boolean sourceExists(long documentId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM documents WHERE id = :id AND deleted_at IS NULL)
                """, Map.of("id", documentId), Boolean.class));
    }

    // 검증한 Q&A 원문·출처와 공개 사업을 함께 저장한다.
    public long create(
            NlpQaSaveRequest request, // 등록할 Q&A 원문·공개 범위·출처
            List<Long> businessIds, // 검증한 공개 사업 ID
            Long sourceDocumentId, // 검증한 출처 문서 ID, 없으면 null
            Instant now // 생성·변경 시각
    ) {
        var parameters = new MapSqlParameterSource("key", request.qaKey())
                .addValue("question", request.question()).addValue("answer", request.answer())
                .addValue("scope", request.businessScope()).addValue("source", sourceDocumentId)
                .addValue("page", request.sourcePage()).addValue("active", request.active())
                .addValue("now", Timestamp.from(now));
        long id = jdbc.queryForObject("""
                INSERT INTO qa_entries (qa_key, question, answer, business_scope, source_document_id,
                    source_page, is_active, created_at, updated_at)
                VALUES (:key, :question, :answer, :scope, :source, :page, :active, :now, :now)
                RETURNING id
                """, parameters, Long.class);
        for (long businessId : businessIds) {
            jdbc.update("INSERT INTO qa_businesses (qa_id, business_id) VALUES (:id, :business)",
                    Map.of("id", id, "business", businessId));
        }
        return id;
    }

    // Q&A ID·생성 시각·의도 FK를 유지하고 원문·출처·공개 사업·상태를 교체한다.
    public void update(
            long qaId, // 수정할 Q&A ID
            NlpQaSaveRequest request, // 저장할 원문·범위·출처·상태
            List<Long> businessIds, // 검증한 공개 사업 ID
            Long sourceDocumentId, // 검증한 출처 문서 ID, 없으면 null
            Instant now // 변경 시각
    ) {
        var parameters = new MapSqlParameterSource("id", qaId).addValue("key", request.qaKey())
                .addValue("question", request.question()).addValue("answer", request.answer())
                .addValue("scope", request.businessScope()).addValue("source", sourceDocumentId)
                .addValue("page", request.sourcePage()).addValue("active", request.active())
                .addValue("now", Timestamp.from(now));
        jdbc.update("""
                UPDATE qa_entries SET qa_key = :key, question = :question, answer = :answer,
                    business_scope = :scope, source_document_id = :source, source_page = :page,
                    is_active = :active, updated_at = :now WHERE id = :id
                """, parameters);
        jdbc.update("DELETE FROM qa_businesses WHERE qa_id = :id", parameters);
        for (long businessId : businessIds) {
            jdbc.update("INSERT INTO qa_businesses (qa_id, business_id) VALUES (:id, :business)",
                    Map.of("id", qaId, "business", businessId));
        }
    }

    // 비활성·삭제된 출처도 관리 정보로 읽고 페이지 전체의 공개 사업을 일괄 조회한다.
    public NlpQaListResponse findAll(NlpPageQuery query) {
        long total = jdbc.queryForObject("SELECT count(*) FROM qa_entries", Map.of(), Long.class);
        var parameters = new MapSqlParameterSource("limit", query.size())
                .addValue("offset", (long) query.page() * query.size());
        var items = jdbc.query("""
                SELECT q.id, q.qa_key, q.question, q.business_scope, q.is_active,
                    q.source_document_id, q.source_page, d.title, d.deleted_at
                FROM qa_entries q LEFT JOIN documents d ON d.id = q.source_document_id
                ORDER BY q.id LIMIT :limit OFFSET :offset
                """, parameters, (row, index) -> new NlpQaListResponse.Item(
                row.getString("id"), row.getString("qa_key"), row.getString("question"),
                row.getString("business_scope"), List.of(),
                row.getString("source_document_id") == null ? null : new NlpQaListResponse.Source(
                        row.getString("source_document_id"), row.getString("title"),
                        row.getObject("source_page", Integer.class), row.getTimestamp("deleted_at") != null
                ), row.getBoolean("is_active")
        ));
        var businesses = findBusinesses(items.stream().map(item -> Long.valueOf(item.id())).toList());
        var result = items.stream().map(item -> new NlpQaListResponse.Item(
                item.id(), item.qaKey(), item.question(), item.businessScope(),
                businesses.getOrDefault(item.id(), List.of()), item.source(), item.active()
        )).toList();
        return new NlpQaListResponse(result, query.page(), query.size(), total,
                (int) ((total + query.size() - 1) / query.size()));
    }

    // 같은 스냅샷에서 읽은 지식 판과 Q&A·공개 사업을 편집 필드로 반환한다.
    public Optional<NlpQaDetailResponse> findDetail(long qaId, long revision) {
        var items = jdbc.query("""
                SELECT id, qa_key, question, answer, business_scope, source_document_id, source_page, is_active
                FROM qa_entries WHERE id = :id
                """, Map.of("id", qaId), (row, index) -> new NlpQaDetailResponse(
                row.getString("id"), revision, row.getString("qa_key"), row.getString("question"),
                row.getString("answer"), row.getString("business_scope"), List.of(),
                row.getString("source_document_id"), row.getObject("source_page", Integer.class), row.getBoolean("is_active")
        ));
        if (items.isEmpty()) {
            return Optional.empty();
        }
        var item = items.getFirst();
        var businesses = jdbc.query("""
                SELECT business_id FROM qa_businesses WHERE qa_id = :id ORDER BY business_id
                """, Map.of("id", qaId), (row, index) -> row.getString("business_id"));
        return Optional.of(new NlpQaDetailResponse(
                item.id(), revision, item.qaKey(), item.question(), item.answer(), item.businessScope(), businesses,
                item.sourceDocumentId(), item.sourcePage(), item.active()
        ));
    }

    // 사업 연결은 현재 페이지 전체를 한 번에 읽어 항목별 추가 쿼리를 피한다.
    private Map<String, List<NlpQaListResponse.Business>> findBusinesses(List<Long> ids) {
        Map<String, List<NlpQaListResponse.Business>> result = new HashMap<>();
        if (ids.isEmpty()) {
            return result;
        }
        jdbc.query("""
                SELECT qb.qa_id, b.id, b.name, b.is_active
                FROM qa_businesses qb JOIN businesses b ON b.id = qb.business_id
                WHERE qb.qa_id IN (:ids) ORDER BY qb.qa_id, b.id
                """, Map.of("ids", ids), row -> {
            result.computeIfAbsent(row.getString("qa_id"), ignored -> new ArrayList<>())
                    .add(new NlpQaListResponse.Business(
                            row.getString("id"), row.getString("name"), row.getBoolean("is_active")
                    ));
        });
        return result;
    }
}

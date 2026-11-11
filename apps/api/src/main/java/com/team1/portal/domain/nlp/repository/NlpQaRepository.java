package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.NlpQaDetailResponse;
import com.team1.portal.domain.nlp.dto.NlpQaListResponse;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class NlpQaRepository {
    private final NamedParameterJdbcTemplate jdbc;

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

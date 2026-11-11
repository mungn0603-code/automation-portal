package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.NlpIntentCreateRequest;
import com.team1.portal.domain.nlp.dto.NlpIntentExamplesResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentListResponse;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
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
public class NlpIntentRepository {
    private final NamedParameterJdbcTemplate jdbc;

    // 기존 의도 키와 정확히 일치하는 등록이 있는지 확인한다.
    public boolean keyExists(String key) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM nlp_intents WHERE intent_key = :key)",
                Map.of("key", key), Boolean.class
        ));
    }

    // 지정 사업이 모두 활성 상태인지 확인한다.
    public boolean businessesExist(List<Long> ids) {
        return ids.isEmpty() || jdbc.queryForObject(
                "SELECT count(*) FROM businesses WHERE id IN (:ids) AND is_active = true",
                Map.of("ids", ids), Long.class) == ids.size();
    }

    // 삭제되지 않은 문서 또는 등록된 Q&A 대상인지 확인한다.
    public boolean targetExists(String type, long id) {
        String sql = "QA".equals(type)
                ? "SELECT EXISTS (SELECT 1 FROM qa_entries WHERE id = :id)"
                : "SELECT EXISTS (SELECT 1 FROM documents WHERE id = :id AND deleted_at IS NULL)";
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, Map.of("id", id), Boolean.class));
    }

    // 검증한 의도와 공개 사업·초기 예시를 함께 저장한다.
    public long create(
            NlpIntentCreateRequest request,
            List<Long> businessIds,
            Instant now
    ) {
        var parameters = new MapSqlParameterSource("key", request.intentKey())
                .addValue("name", request.name()).addValue("scope", request.businessScope())
                .addValue("type", request.targetType())
                .addValue("qa", request.qaId() == null ? null : Long.valueOf(request.qaId()))
                .addValue("doc", request.documentId() == null ? null : Long.valueOf(request.documentId()))
                .addValue("path", request.path()).addValue("active", request.active())
                .addValue("now", Timestamp.from(now));
        long id = jdbc.queryForObject("""
                INSERT INTO nlp_intents (intent_key, name, business_scope, target_type,
                    qa_id, document_id, screen_path, is_active, created_at, updated_at)
                VALUES (:key, :name, :scope, :type, :qa, :doc, :path, :active, :now, :now)
                RETURNING id
                """, parameters, Long.class);
        for (long businessId : businessIds) {
            jdbc.update("INSERT INTO nlp_intent_businesses (intent_id, business_id) VALUES (:id, :business)",
                    Map.of("id", id, "business", businessId));
        }
        for (String example : request.examples()) {
            jdbc.update("""
                    INSERT INTO nlp_intent_examples (intent_id, example, created_at) VALUES (:id, :example, :now)
                    """, new MapSqlParameterSource("id", id).addValue("example", example)
                    .addValue("now", Timestamp.from(now)));
        }
        return id;
    }

    // 관리용 의도 목록과 대상·예시 수를 읽고 현재 페이지의 공개 사업을 일괄 조회한다.
    public NlpIntentListResponse findAll(NlpPageQuery query) {
        long total = jdbc.queryForObject("SELECT count(*) FROM nlp_intents", Map.of(), Long.class);
        var parameters = new MapSqlParameterSource("limit", query.size())
                .addValue("offset", (long) query.page() * query.size());
        var items = jdbc.query("""
                SELECT i.id, i.intent_key, i.name, i.business_scope, i.target_type,
                    i.qa_id, q.qa_key, i.document_id, d.title AS document_title,
                    i.screen_path, i.is_active,
                    (SELECT count(*) FROM nlp_intent_examples e WHERE e.intent_id = i.id) AS example_count
                FROM nlp_intents i
                LEFT JOIN qa_entries q ON q.id = i.qa_id
                LEFT JOIN documents d ON d.id = i.document_id
                ORDER BY i.id LIMIT :limit OFFSET :offset
                """, parameters, (row, index) -> new NlpIntentListResponse.Item(
                row.getString("id"), row.getString("intent_key"), row.getString("name"),
                row.getString("business_scope"), List.of(),
                new NlpIntentListResponse.Target(
                        row.getString("target_type"), row.getString("qa_id"), row.getString("qa_key"),
                        row.getString("document_id"), row.getString("document_title"), row.getString("screen_path")
                ), row.getBoolean("is_active"), row.getLong("example_count")
        ));
        var businesses = findBusinesses(items.stream().map(item -> Long.valueOf(item.id())).toList());
        var result = items.stream().map(item -> new NlpIntentListResponse.Item(
                item.id(), item.intentKey(), item.name(), item.businessScope(),
                businesses.getOrDefault(item.id(), List.of()), item.target(), item.active(), item.exampleCount()
        )).toList();
        return new NlpIntentListResponse(result, query.page(), query.size(), total,
                (int) ((total + query.size() - 1) / query.size()));
    }

    // 의도 존재 여부와 예시가 없는 상태를 구분하고 예시 원문을 페이지로 읽는다.
    public Optional<NlpIntentExamplesResponse> findExamples(long intentId, NlpPageQuery query) {
        var parameters = new MapSqlParameterSource("id", intentId)
                .addValue("limit", query.size()).addValue("offset", (long) query.page() * query.size());
        boolean exists = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM nlp_intents WHERE id = :id)", parameters, Boolean.class
        ));
        if (!exists) {
            return Optional.empty();
        }
        long total = jdbc.queryForObject(
                "SELECT count(*) FROM nlp_intent_examples WHERE intent_id = :id", parameters, Long.class
        );
        var items = jdbc.query("""
                SELECT id, example FROM nlp_intent_examples WHERE intent_id = :id
                ORDER BY id LIMIT :limit OFFSET :offset
                """, parameters, (row, index) -> new NlpIntentExamplesResponse.Example(
                row.getString("id"), row.getString("example")
        ));
        return Optional.of(new NlpIntentExamplesResponse(
                Long.toString(intentId), items, query.page(), query.size(), total,
                (int) ((total + query.size() - 1) / query.size())
        ));
    }

    // 사업 연결은 페이지 전체를 한 번에 읽어 의도별 추가 쿼리를 피한다.
    private Map<String, List<NlpIntentListResponse.Business>> findBusinesses(List<Long> ids) {
        Map<String, List<NlpIntentListResponse.Business>> result = new HashMap<>();
        if (ids.isEmpty()) {
            return result;
        }
        jdbc.query("""
                SELECT ib.intent_id, b.id, b.name, b.is_active
                FROM nlp_intent_businesses ib JOIN businesses b ON b.id = ib.business_id
                WHERE ib.intent_id IN (:ids) ORDER BY ib.intent_id, b.id
                """, new MapSqlParameterSource("ids", ids), row -> {
            result.computeIfAbsent(row.getString("intent_id"), ignored -> new ArrayList<>())
                    .add(new NlpIntentListResponse.Business(
                            row.getString("id"), row.getString("name"), row.getBoolean("is_active")
                    ));
        });
        return result;
    }
}

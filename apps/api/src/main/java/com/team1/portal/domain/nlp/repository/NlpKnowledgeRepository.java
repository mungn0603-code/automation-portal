package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.NlpKnowledgeRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class NlpKnowledgeRepository {
    private final NamedParameterJdbcTemplate jdbc;

    // 호출자가 연 반복 읽기 트랜잭션에서 전송 가능한 전체 원본을 조립한다.
    public NlpKnowledgeRequest findSnapshot(long revision) {
        var intents = jdbc.query("""
                SELECT i.intent_key, i.name, i.target_type,
                    CASE WHEN i.business_scope = 'ALL' THEN '' ELSE (
                        SELECT string_agg(b.name, ';' ORDER BY b.id)
                        FROM nlp_intent_businesses ib JOIN businesses b ON b.id = ib.business_id
                        WHERE ib.intent_id = i.id
                    ) END AS business,
                    CASE i.target_type WHEN 'QA' THEN q.qa_key
                        WHEN 'DOC' THEN d.title ELSE i.screen_path END AS target
                FROM nlp_intents i
                LEFT JOIN qa_entries q ON q.id = i.qa_id
                LEFT JOIN documents d ON d.id = i.document_id
                WHERE i.is_active = true AND (
                    i.target_type = 'SCREEN'
                    OR (i.target_type = 'QA' AND q.is_active = true)
                    OR (i.target_type = 'DOC' AND d.id IS NOT NULL AND d.deleted_at IS NULL)
                )
                ORDER BY i.id
                """, new MapSqlParameterSource(), (row, index) -> new NlpKnowledgeRequest.Intent(
                row.getString("intent_key"), row.getString("name"), row.getString("business"),
                row.getString("target_type"), row.getString("target")
        ));
        var examples = intents.isEmpty() ? List.<NlpKnowledgeRequest.Example>of() : jdbc.query("""
                SELECT i.intent_key, e.example
                FROM nlp_intent_examples e JOIN nlp_intents i ON i.id = e.intent_id
                WHERE i.intent_key IN (:keys)
                ORDER BY i.id, e.id
                """, new MapSqlParameterSource("keys", intents.stream()
                .map(NlpKnowledgeRequest.Intent::intentKey).toList()), (row, index) -> new NlpKnowledgeRequest.Example(
                row.getString("intent_key"), row.getString("example")
        ));
        var qa = jdbc.query("""
                SELECT q.qa_key, q.question, q.answer, CASE WHEN d.id IS NOT NULL THEN q.source_page ELSE NULL END AS source_page,
                    COALESCE(d.title, '') AS source_doc,
                    CASE WHEN q.business_scope = 'ALL' THEN '' ELSE (
                        SELECT string_agg(b.name, ';' ORDER BY b.id)
                        FROM qa_businesses qb JOIN businesses b ON b.id = qb.business_id
                        WHERE qb.qa_id = q.id
                    ) END AS business
                FROM qa_entries q LEFT JOIN documents d ON d.id = q.source_document_id AND d.deleted_at IS NULL
                WHERE q.is_active = true
                ORDER BY q.id
                """, new MapSqlParameterSource(), (row, index) -> new NlpKnowledgeRequest.Qa(
                row.getString("qa_key"), row.getString("business"), row.getString("question"),
                row.getString("answer"), row.getString("source_doc"), row.getObject("source_page", Integer.class)
        ));
        return new NlpKnowledgeRequest(revision, intents, examples, qa);
    }

    // 활성 사업의 공통·지정 자료를 같은 DB 스냅샷에서 읽으며 사용자의 역할 검사는 호출자가 수행한다.
    public AllowedSources findAllowedSources(long businessId) {
        List<String> docIds = new ArrayList<>();
        List<String> qaKeys = new ArrayList<>();
        jdbc.query("""
                WITH active_business AS (
                    SELECT id FROM businesses WHERE id = :businessId AND is_active = true
                )
                SELECT 'DOC' AS source_type, CAST(d.id AS text) AS source_key
                FROM documents d CROSS JOIN active_business b
                WHERE d.deleted_at IS NULL AND d.source_type = 'FILE' AND d.index_status = 'READY'
                  AND (
                      (d.business_scope = 'ALL' AND NOT EXISTS (
                          SELECT 1 FROM document_businesses db WHERE db.document_id = d.id
                      ))
                      OR (d.business_scope = 'SELECTED' AND EXISTS (
                          SELECT 1 FROM document_businesses db
                          WHERE db.document_id = d.id AND db.business_id = b.id
                      ))
                  )
                UNION ALL
                SELECT 'QA' AS source_type, q.qa_key AS source_key
                FROM qa_entries q CROSS JOIN active_business b
                WHERE q.is_active = true
                  AND (
                      (q.business_scope = 'ALL' AND NOT EXISTS (
                          SELECT 1 FROM qa_businesses qb WHERE qb.qa_id = q.id
                      ))
                      OR (q.business_scope = 'SELECTED' AND EXISTS (
                          SELECT 1 FROM qa_businesses qb WHERE qb.qa_id = q.id AND qb.business_id = b.id
                      ))
                  )
                ORDER BY source_type, source_key
                """, new MapSqlParameterSource("businessId", businessId), row -> {
            if ("DOC".equals(row.getString("source_type"))) {
                docIds.add(row.getString("source_key"));
            } else {
                qaKeys.add(row.getString("source_key"));
            }
        });
        return new AllowedSources(docIds, qaKeys);
    }

    public record AllowedSources(
            List<String> docIds, // NLP에 전달할 문서 ID. 문서 색인에도 같은 DB ID 문자열 사용

            List<String> qaKeys // NLP에 전달할 Q&A 키. 의도 범위와 별개로 Q&A 자체 범위 적용
    ) {
        // 조회 결과를 복사해 호출자가 허용 목록을 임의로 늘리지 못하게 한다.
        public AllowedSources {
            docIds = List.copyOf(docIds);
            qaKeys = List.copyOf(qaKeys);
        }
    }
}

package com.team1.portal.domain.nlp.repository;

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

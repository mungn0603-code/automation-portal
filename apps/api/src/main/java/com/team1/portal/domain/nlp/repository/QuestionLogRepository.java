package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.nlp.dto.QuestionLogResponse;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class QuestionLogRepository {
    // 질문과 선택 알림을 구분해 통계에서 알림을 새 질문으로 세지 않는다.
    public enum RequestType {
        QUESTION, CANDIDATE_SELECTED, NONE_SELECTED
    }

    private final NamedParameterJdbcTemplate jdbc;

    // 검증된 마스킹 질문과 실제 반환 결과를 한 행으로 저장한다.
    public void save(Entry entry) {
        var parameters = new MapSqlParameterSource()
                .addValue("userId", entry.userId())
                .addValue("businessId", entry.businessId())
                .addValue("conversationId", entry.conversationId())
                .addValue("requestType", entry.requestType().name())
                .addValue("maskedQuery", entry.maskedQuery())
                .addValue("status", entry.status())
                .addValue("intentKey", entry.intentKey())
                .addValue("confidence", entry.confidence())
                .addValue("contextUsed", entry.contextUsed())
                .addValue("responseSnapshot", entry.responseSnapshot())
                .addValue("intentsSnapshot", entry.intentsSnapshot())
                .addValue("createdAt", Timestamp.from(entry.createdAt()));
        jdbc.update("""
                INSERT INTO question_logs (user_id, business_id, conversation_id, request_type, masked_query,
                    status, intent_key, confidence, context_used, response_snapshot, intents_snapshot, created_at)
                VALUES (:userId, :businessId, :conversationId, :requestType, :maskedQuery,
                    :status, :intentKey, :confidence, :contextUsed,
                    CAST(:responseSnapshot AS jsonb), CAST(:intentsSnapshot AS jsonb), :createdAt)
                """, parameters);
    }

    // 기록 시각·ID 역순으로 메타데이터만 조회하고 과거 답변 스냅샷은 반환하지 않는다.
    public QuestionLogResponse findAll(QuestionLogQuery query) {
        var where = new StringBuilder(" WHERE 1 = 1");
        var parameters = new MapSqlParameterSource();
        if (query.businessId() != null) {
            where.append(" AND business_id = :businessId");
            parameters.addValue("businessId", Long.parseLong(query.businessId()));
        }
        if (query.status() != null) {
            where.append(" AND status = :status");
            parameters.addValue("status", query.status());
        }
        if (query.requestType() != null) {
            where.append(" AND request_type = :requestType");
            parameters.addValue("requestType", query.requestType());
        }
        long total = jdbc.queryForObject("SELECT count(*) FROM question_logs" + where, parameters, Long.class);
        parameters.addValue("limit", query.size())
                .addValue("offset", (long) query.page() * query.size());
        var items = jdbc.query("""
                SELECT id, user_id, business_id, conversation_id, request_type, masked_query,
                    status, intent_key, confidence, context_used, created_at
                FROM question_logs
                """ + where + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset",
                parameters, (row, index) -> new QuestionLogResponse.Item(
                        row.getString("id"), row.getString("user_id"), row.getString("business_id"),
                        row.getObject("conversation_id", UUID.class), row.getString("request_type"),
                        row.getString("masked_query"), row.getString("status"), row.getString("intent_key"),
                        row.getObject("confidence", Double.class), row.getBoolean("context_used"),
                        row.getTimestamp("created_at").toInstant()
                ));
        return new QuestionLogResponse(items, query.page(), query.size(), total,
                (int) ((total + query.size() - 1) / query.size()));
    }

    public record Entry(
            long userId, // 실제 질문 사용자 ID

            long businessId, // 질문 당시 선택 사업 ID

            UUID conversationId, // 화면 채팅창 ID. 사용자·사업과 묶어서 구분

            RequestType requestType, // 일반 질문·후보 선택·해당 없음 알림

            String maskedQuery, // 개인정보가 가려진 현재 질문. 원문 대체 저장 금지

            String status, // NLP 결과 상태

            String intentKey, // 최종 반환 의도. 의도가 없으면 null

            Double confidence, // 현재 질문 단독 점수. 선택 알림에서는 null 가능

            boolean contextUsed, // 문맥 후보 사용 여부

            String responseSnapshot, // 실제 화면 반환 답변·후보·안내 JSON. 원문·내부 문맥 ID 없음

            String intentsSnapshot, // 당시 상위 의도 순위 JSON 배열

            Instant createdAt // 서버 기록 시각
    ) {
    }
}

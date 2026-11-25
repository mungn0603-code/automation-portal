package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.nlp.dto.QuestionHandlingResponse;
import com.team1.portal.domain.nlp.dto.QuestionLogResponse;
import com.team1.portal.domain.nlp.dto.QuestionStatsResponse;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.Optional;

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
        if (query.handled() != null) {
            where.append(" AND status = 'no_answer' AND handled_at IS ")
                    .append(query.handled() ? "NOT NULL" : "NULL");
        }
        long total = jdbc.queryForObject("SELECT count(*) FROM question_logs" + where, parameters, Long.class);
        parameters.addValue("limit", query.size())
                .addValue("offset", (long) query.page() * query.size());
        var items = jdbc.query("""
                SELECT id, user_id, business_id, conversation_id, request_type, masked_query,
                    status, intent_key, confidence, context_used, handled_by, handled_at, created_at
                FROM question_logs
                """ + where + " ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset",
                parameters, (row, index) -> new QuestionLogResponse.Item(
                        row.getString("id"), row.getString("user_id"), row.getString("business_id"),
                        row.getObject("conversation_id", UUID.class), row.getString("request_type"),
                        row.getString("masked_query"), row.getString("status"), row.getString("intent_key"),
                        row.getObject("confidence", Double.class), row.getBoolean("context_used"),
                        row.getString("handled_by"),
                        row.getTimestamp("handled_at") == null ? null : row.getTimestamp("handled_at").toInstant(),
                        row.getTimestamp("created_at").toInstant()
                ));
        return new QuestionLogResponse(items, query.page(), query.size(), total,
                (int) ((total + query.size() - 1) / query.size()));
    }

    // [from, to) 기간의 질문 결과·선택 알림 건수, 자주 답한 의도, 자주 나온 답 없음 문장을 집계한다.
    public QuestionStatsResponse stats(Long businessId, Instant from, Instant to) {
        var parameters = new MapSqlParameterSource()
                .addValue("from", Timestamp.from(from))
                .addValue("to", Timestamp.from(to));
        var where = " WHERE q.created_at >= :from AND q.created_at < :to";
        if (businessId != null) {
            where += " AND q.business_id = :businessId";
            parameters.addValue("businessId", businessId);
        }
        var counts = jdbc.queryForObject("""
                SELECT
                    count(*) FILTER (WHERE request_type = 'QUESTION') AS questions,
                    count(*) FILTER (WHERE request_type = 'QUESTION' AND status = 'answered') AS answered,
                    count(*) FILTER (WHERE request_type = 'QUESTION' AND status = 'clarify') AS clarify,
                    count(*) FILTER (WHERE request_type = 'QUESTION' AND status = 'no_answer') AS no_answer,
                    count(*) FILTER (WHERE request_type = 'QUESTION' AND status = 'pii_warning') AS pii_warning,
                    count(*) FILTER (WHERE request_type = 'CANDIDATE_SELECTED') AS candidate_selected,
                    count(*) FILTER (WHERE request_type = 'NONE_SELECTED') AS none_selected
                FROM question_logs q""" + where, parameters, (row, index) -> new QuestionStatsResponse.Counts(
                row.getLong("questions"), row.getLong("answered"), row.getLong("clarify"),
                row.getLong("no_answer"), row.getLong("pii_warning"),
                row.getLong("candidate_selected"), row.getLong("none_selected")
        ));
        var topIntents = jdbc.query("""
                SELECT q.intent_key, i.name, count(*) AS count
                FROM question_logs q LEFT JOIN nlp_intents i ON i.intent_key = q.intent_key
                """ + where + """
                 AND q.request_type = 'QUESTION' AND q.status = 'answered' AND q.intent_key IS NOT NULL
                GROUP BY q.intent_key, i.name ORDER BY count DESC, q.intent_key LIMIT 10
                """, parameters, (row, index) -> new QuestionStatsResponse.IntentCount(
                row.getString("intent_key"), row.getString("name"), row.getLong("count")
        ));
        var topNoAnswer = jdbc.query("""
                SELECT masked_query, count(*) AS count, max(created_at) AS last_asked_at
                FROM question_logs q""" + where + """
                 AND q.request_type = 'QUESTION' AND q.status = 'no_answer'
                GROUP BY masked_query ORDER BY count DESC, last_asked_at DESC LIMIT 10
                """, parameters, (row, index) -> new QuestionStatsResponse.QueryCount(
                row.getString("masked_query"), row.getLong("count"), row.getTimestamp("last_asked_at").toInstant()
        ));
        return new QuestionStatsResponse(from, to, counts, topIntents, topNoAnswer);
    }

    // 처리·삭제 요청을 직렬화하고 최초 처리 정보를 읽는다.
    public Optional<HandlingTarget> findForUpdate(long id) {
        var rows = jdbc.query("""
                SELECT id, status, handled_by, handled_at FROM question_logs WHERE id = :id FOR UPDATE
                """, new MapSqlParameterSource("id", id), (row, index) -> new HandlingTarget(
                row.getLong("id"), row.getString("status"), row.getString("handled_by"),
                row.getTimestamp("handled_at") == null ? null : row.getTimestamp("handled_at").toInstant()
        ));
        return rows.stream().findFirst();
    }

    // 같은 트랜잭션에서 잠근 답 없음 기록의 처리 상태만 변경한다.
    public void markHandled(long id, long actorId, Instant handledAt) {
        jdbc.update("""
                UPDATE question_logs SET handled_by = :actorId, handled_at = :handledAt WHERE id = :id
                """, new MapSqlParameterSource("id", id)
                .addValue("actorId", actorId).addValue("handledAt", Timestamp.from(handledAt)));
    }

    // 잠근 기록 한 건을 질문·응답 스냅샷과 함께 물리 삭제한다.
    public void delete(long id) {
        jdbc.update("DELETE FROM question_logs WHERE id = :id", new MapSqlParameterSource("id", id));
    }

    public record HandlingTarget(
            long id, // 잠근 질문 기록 ID

            String status, // 원래 NLP 결과. 처리해도 변경하지 않음

            String handledBy, // 기존 처리 관리자 ID. 미처리는 null

            Instant handledAt // 기존 처리 시각. 미처리는 null
    ) {
        // 처리 메타데이터만 반환하며 질문 내용과 과거 답변은 노출하지 않는다.
        public QuestionHandlingResponse toResponse() {
            return new QuestionHandlingResponse(Long.toString(id), handledBy, handledAt);
        }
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

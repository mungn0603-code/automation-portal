package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.QuestionRetentionResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

@Repository
@RequiredArgsConstructor
public class QuestionRetentionRepository {
    private final JdbcTemplate jdbc;

    // 변경 요청은 단일 설정 행을 잠가 버전 검사와 저장을 직렬화한다.
    public QuestionRetentionResponse find(boolean forUpdate) {
        return jdbc.queryForObject("""
                SELECT version, retention_days, updated_by, updated_at
                FROM question_retention_settings WHERE id = 1
                """ + (forUpdate ? " FOR UPDATE" : ""), this::map);
    }

    // 실제 설정 변경과 버전 증가를 저장하고 DB에 반영한 값을 반환한다.
    public QuestionRetentionResponse update(
            Integer retentionDays, // null은 삭제 안 함
            long actorId, // 변경 관리자
            Instant now // 서버 변경 시각
    ) {
        return jdbc.queryForObject("""
                UPDATE question_retention_settings
                SET retention_days = ?, version = version + 1, updated_by = ?, updated_at = ?
                WHERE id = 1
                RETURNING version, retention_days, updated_by, updated_at
                """, this::map, retentionDays, actorId, Timestamp.from(now));
    }

    // 오래된 처리 가능 기록을 제한 건수만 삭제하고 내용 없는 시스템 감사를 함께 저장한다.
    public int deleteExpired(
            Instant cutoff, // 생성 시각이 이 기준보다 이전인 기록만 삭제
            int batchSize, // 한 트랜잭션의 최대 삭제 수
            int retentionDays, // 감사에 남길 적용 보관 일수
            Instant now // 시스템 감사 시각
    ) {
        return jdbc.queryForObject("""
                WITH candidates AS (
                    SELECT id FROM question_logs
                    WHERE created_at < ? AND (status <> 'no_answer' OR handled_at IS NOT NULL)
                    ORDER BY created_at, id
                    LIMIT ? FOR UPDATE SKIP LOCKED
                ), deleted AS (
                    DELETE FROM question_logs q USING candidates c
                    WHERE q.id = c.id RETURNING q.id
                ), audit AS (
                    INSERT INTO audit_logs (actor_id, action, target_type, target_id, after_data, created_at)
                    SELECT NULL, 'PURGE_QUESTION_LOGS', 'QUESTION_RETENTION', 1,
                        jsonb_build_object('deletedCount', count(*), 'retentionDays', CAST(? AS int),
                            'cutoff', CAST(? AS timestamptz)), ?
                    FROM deleted HAVING count(*) > 0
                    RETURNING id
                )
                SELECT count(*) FROM deleted
                """, Integer.class,
                Timestamp.from(cutoff), batchSize, retentionDays, Timestamp.from(cutoff), Timestamp.from(now)
        );
    }

    // JDBC의 nullable 보관 일수와 관리자 ID를 API 형식으로 읽는다.
    private QuestionRetentionResponse map(ResultSet row, int rowNumber) throws SQLException {
        return new QuestionRetentionResponse(
                row.getLong("version"), row.getObject("retention_days", Integer.class),
                row.getString("updated_by"), row.getTimestamp("updated_at").toInstant()
        );
    }
}

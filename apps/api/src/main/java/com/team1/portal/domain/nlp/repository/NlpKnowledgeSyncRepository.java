package com.team1.portal.domain.nlp.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.REQUIRES_NEW)
public class NlpKnowledgeSyncRepository {
    private final NamedParameterJdbcTemplate jdbc;

    // 짧은 트랜잭션에서 실행권을 임대하고 외부 호출 전에 DB 잠금을 해제한다.
    public Claim claim(Instant now, Duration lease) {
        var rows = jdbc.query("""
                SELECT revision, sync_attempts, sync_error
                FROM nlp_knowledge_state WHERE id = 1
                  AND (sync_token IS NULL OR sync_lease_until <= :now)
                  AND sync_next_attempt_at <= :now
                FOR UPDATE SKIP LOCKED
                """, new MapSqlParameterSource("now", Timestamp.from(now)), (row, index) -> new Claim(
                UUID.randomUUID(), row.getLong("revision"),
                row.getInt("sync_attempts"), row.getString("sync_error")
        ));
        if (rows.isEmpty()) {
            return null;
        }
        Claim claim = rows.getFirst();
        jdbc.update("""
                UPDATE nlp_knowledge_state SET sync_token = :token, sync_lease_until = :until,
                    sync_status = 'SYNCING'
                WHERE id = 1
                """, new MapSqlParameterSource("token", claim.token())
                .addValue("until", Timestamp.from(now.plus(lease))));
        return claim;
    }

    // 자신의 실행권만 완료하고 새 원본 변경·수동 재시도 예약은 덮어쓰지 않는다.
    public void finish(
            Claim claim, // 현재 실행 토큰·시작 시 원본 판
            long revision, // 실제로 조회해 처리한 원본 판
            Long observedRevision, // 확인한 NLP 판
            boolean observed, // health 또는 교체 성공으로 NLP 판을 확인했는지 여부
            String status, // 원본 판이 유지된 경우의 결과 상태
            int attempts, // 이번 실패를 포함한 연속 실패 수
            String error, // 원문 없는 실패 종류
            Instant now, // 처리 종료 시각
            Duration delay // 다음 확인까지 대기 시간
    ) {
        jdbc.update("""
                UPDATE nlp_knowledge_state SET
                    nlp_revision = CASE WHEN :observed THEN :nlpRevision ELSE nlp_revision END,
                    sync_status = CASE WHEN revision = :revision AND sync_status = 'SYNCING'
                        THEN :status ELSE 'PENDING' END,
                    sync_attempts = CASE WHEN revision = :revision AND sync_status = 'SYNCING'
                        THEN :attempts ELSE sync_attempts END,
                    sync_error = CASE WHEN revision = :revision AND sync_status = 'SYNCING'
                        THEN :error ELSE sync_error END,
                    sync_next_attempt_at = CASE WHEN revision = :revision AND sync_status = 'SYNCING'
                        THEN :next ELSE sync_next_attempt_at END,
                    sync_checked_at = :now, sync_token = NULL, sync_lease_until = NULL
                WHERE id = 1 AND sync_token = :token
                """, new MapSqlParameterSource("token", claim.token()).addValue("revision", revision)
                .addValue("observed", observed).addValue("nlpRevision", observedRevision, java.sql.Types.BIGINT)
                .addValue("status", status).addValue("attempts", attempts).addValue("error", error)
                .addValue("next", Timestamp.from(now.plus(delay))).addValue("now", Timestamp.from(now)));
    }

    public record Claim(
            UUID token, // 동시 실행·만료된 실행을 구분할 실행권

            long revision, // 실행 시작 시 Spring 원본 판

            int attempts, // 현재 판의 연속 실패 수

            String error // 이전 실패 종류
    ) {
    }
}

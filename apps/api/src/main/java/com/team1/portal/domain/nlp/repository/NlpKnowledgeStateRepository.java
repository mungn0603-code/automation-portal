package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.NlpKnowledgeRevisionResponse;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeSyncResponse;
import com.team1.portal.domain.nlp.event.NlpKnowledgeChanged;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;

@Repository
@RequiredArgsConstructor
public class NlpKnowledgeStateRepository {
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    // 원본 변경을 직렬화하도록 단일 판 행을 잠근다.
    public long lockRevision() {
        return jdbc.queryForObject(
                "SELECT revision FROM nlp_knowledge_state WHERE id = 1 FOR UPDATE", Long.class
        );
    }

    // 원본 변경과 같은 트랜잭션에서 판과 변경 시각을 갱신한다.
    public long advance(Instant now) {
        long revision = jdbc.queryForObject("""
                UPDATE nlp_knowledge_state SET revision = revision + 1, updated_at = ?,
                    sync_status = 'PENDING', sync_attempts = 0, sync_error = NULL, sync_next_attempt_at = ?
                WHERE id = 1 RETURNING revision
                """, Long.class, Timestamp.from(now), Timestamp.from(now));
        events.publishEvent(new NlpKnowledgeChanged(revision));
        return revision;
    }

    // 원문 없이 관리자에게 현재 판의 마지막 반영 상태를 제공한다.
    public NlpKnowledgeSyncResponse findSyncStatus() {
        return jdbc.queryForObject("""
                SELECT revision, sync_status, nlp_revision, sync_attempts, sync_error,
                    sync_checked_at, sync_next_attempt_at
                FROM nlp_knowledge_state WHERE id = 1
                """, (row, index) -> new NlpKnowledgeSyncResponse(
                row.getLong("revision"), row.getString("sync_status"), row.getObject("nlp_revision", Long.class),
                row.getInt("sync_attempts"), row.getString("sync_error"),
                row.getTimestamp("sync_checked_at") == null ? null : row.getTimestamp("sync_checked_at").toInstant(),
                row.getTimestamp("sync_next_attempt_at").toInstant()
        ));
    }

    // 관리자가 재시도하면 높은 NLP 판 충돌만 해소하고 진행 중 실행권은 유지한다.
    public void retry(Instant now) {
        long revision = lockRevision();
        var state = findSyncStatus();
        if ("STALE_REVISION".equals(state.error())
                && state.nlpRevision() != null && state.nlpRevision() >= revision) {
            try {
                revision = Math.incrementExact(state.nlpRevision());
            } catch (ArithmeticException exception) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
        }
        long reservedRevision = jdbc.queryForObject("""
                UPDATE nlp_knowledge_state SET revision = ?,
                    updated_at = CASE WHEN revision <> ? THEN ? ELSE updated_at END,
                    sync_status = 'PENDING', sync_attempts = 0,
                    sync_error = NULL, sync_next_attempt_at = ?
                WHERE id = 1 RETURNING revision
                """, Long.class, revision, revision, Timestamp.from(now), Timestamp.from(now));
        events.publishEvent(new NlpKnowledgeChanged(reservedRevision));
    }

    // 전체 지식의 단일 판 번호를 읽는다.
    public NlpKnowledgeRevisionResponse find() {
        return jdbc.queryForObject("""
                SELECT revision, updated_at FROM nlp_knowledge_state WHERE id = 1
                """, (row, index) -> new NlpKnowledgeRevisionResponse(
                row.getLong("revision"), row.getTimestamp("updated_at").toInstant()
        ));
    }
}

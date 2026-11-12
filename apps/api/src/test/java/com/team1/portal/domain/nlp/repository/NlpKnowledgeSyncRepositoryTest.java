package com.team1.portal.domain.nlp.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class NlpKnowledgeSyncRepositoryTest {
    private static final Instant NOW = Instant.parse("2026-11-13T00:00:00Z");
    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private NlpKnowledgeStateRepository state;

    private NlpKnowledgeSyncRepository repository;

    // 실제 SQL을 시험 트랜잭션 안에서 실행해 상태 준비와 검증을 모두 롤백한다.
    @BeforeEach
    void setUp() {
        repository = new NlpKnowledgeSyncRepository(new NamedParameterJdbcTemplate(jdbc));
        jdbc.update("""
                UPDATE nlp_knowledge_state SET revision = 12, sync_status = 'PENDING', nlp_revision = 11,
                    sync_attempts = 0, sync_error = NULL, sync_checked_at = NULL,
                    sync_next_attempt_at = ?, sync_token = NULL, sync_lease_until = NULL WHERE id = 1
                """, java.sql.Timestamp.from(NOW));
    }

    // 실행권 중복을 막고 만료 뒤 새 실행권을 얻으면 이전 결과가 새 실행을 덮어쓰지 못한다.
    @Test
    void fencesExpiredWorkerAndPersistsConfirmedRevision() {
        var first = repository.claim(NOW, Duration.ofSeconds(10));
        assertNotNull(first);
        assertNull(repository.claim(NOW.plusSeconds(9), Duration.ofSeconds(10)));
        var second = repository.claim(NOW.plusSeconds(10), Duration.ofSeconds(10));
        assertNotNull(second);
        assertNotEquals(first.token(), second.token());

        repository.finish(first, 12, 12L, true, "SYNCED", 0, null, NOW, Duration.ofMinutes(1));
        assertEquals("SYNCING", state.findSyncStatus().status());
        repository.finish(second, 12, 12L, true, "SYNCED", 0, null, NOW.plusSeconds(11), Duration.ofMinutes(1));
        var result = state.findSyncStatus();
        assertEquals("SYNCED", result.status());
        assertEquals(12L, result.nlpRevision());
        assertEquals(0, result.attempts());
        assertNull(result.error());
        assertNull(repository.claim(NOW.plusSeconds(70), Duration.ofSeconds(10)));
        assertNotNull(repository.claim(NOW.plusSeconds(71), Duration.ofSeconds(10)));
    }

    // 전송 중 새 원본이 확정되면 이전 성공은 최신 판을 반영 완료로 표시하지 않는다.
    @Test
    void preservesPendingNewerRevision() {
        var claim = repository.claim(NOW, Duration.ofSeconds(10));
        state.advance(NOW.plusSeconds(1));
        repository.finish(claim, 12, 12L, true, "SYNCED", 0, null, NOW.plusSeconds(2), Duration.ofMinutes(1));

        var result = state.findSyncStatus();
        assertEquals(13, result.revision());
        assertEquals("PENDING", result.status());
        assertEquals(12L, result.nlpRevision());
        assertNotNull(repository.claim(NOW.plusSeconds(2), Duration.ofSeconds(10)));
    }

    // 같은 판의 수동 재시도도 진행 중 호출의 이전 실패 결과로 취소되지 않는다.
    @Test
    void preservesManualRetryWhileWorkerIsRunning() {
        var claim = repository.claim(NOW, Duration.ofSeconds(10));
        state.retry(NOW.plusSeconds(1));
        repository.finish(claim, 12, 11L, true, "FAILED", 2, "UNAUTHORIZED", NOW.plusSeconds(2), Duration.ofMinutes(1));

        var result = state.findSyncStatus();
        assertEquals(12, result.revision());
        assertEquals("PENDING", result.status());
        assertEquals(0, result.attempts());
        assertNull(result.error());
        assertNotNull(repository.claim(NOW.plusSeconds(2), Duration.ofSeconds(10)));
    }

    // 관측 실패는 이전 판을 보존하고 시드 재시작 확인의 null은 이전 관측값을 지운다.
    @Test
    void distinguishesUnknownObservationFromConfirmedSeedRevision() {
        var first = repository.claim(NOW, Duration.ofSeconds(10));
        repository.finish(first, 12, null, false, "RETRYING", 1, "RETRYABLE", NOW, Duration.ofSeconds(5));
        assertEquals(11L, state.findSyncStatus().nlpRevision());
        assertNull(repository.claim(NOW.plusSeconds(4), Duration.ofSeconds(10)));
        var second = repository.claim(NOW.plusSeconds(5), Duration.ofSeconds(10));
        assertNotNull(second);
        repository.finish(
                second, 12, null, true, "FAILED", 2, "INVALID_KNOWLEDGE",
                NOW.plusSeconds(5), Duration.ofMinutes(1)
        );
        assertNull(state.findSyncStatus().nlpRevision());
    }
}

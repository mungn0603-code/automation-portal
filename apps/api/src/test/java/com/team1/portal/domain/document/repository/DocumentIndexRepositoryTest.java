package com.team1.portal.domain.document.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class DocumentIndexRepositoryTest {
    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DocumentRepository documents;

    private DocumentIndexRepository repository;
    private long id;

    // 원본과 실제 SQL만 시험 트랜잭션에서 준비하고 모두 롤백한다.
    @BeforeEach
    void setUp() {
        repository = new DocumentIndexRepository(new NamedParameterJdbcTemplate(jdbc));
        String key = UUID.randomUUID().toString();
        long type = jdbc.queryForObject("INSERT INTO document_types (name) VALUES (?) RETURNING id", Long.class, key);
        long actor = jdbc.queryForObject("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES (?, '색인 시험', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, key + "@example.com");
        id = jdbc.queryForObject("""
                INSERT INTO documents (title, document_type_id, source_type, storage_key, original_filename,
                    created_by, created_at, updated_at, index_next_attempt_at)
                VALUES (?, ?, 'FILE', ?, 'manual.pdf', ?, now(), now(), '1970-01-01T00:00:00Z') RETURNING id
                """, Long.class, key, type, key + ".pdf", actor);
    }

    // 같은 판 재시도도 새 세대이므로 이전 응답이 대기 상태를 READY로 덮어쓰지 못한다.
    @Test
    void fencesManualRetryAndExpiredOwner() {
        var first = repository.claim(Instant.EPOCH, Duration.ofSeconds(10));
        assertNotNull(first);
        assertEquals(id, first.id());
        assertNull(repository.claim(Instant.EPOCH.plusSeconds(9), Duration.ofSeconds(10)));
        documents.retry(id, Instant.EPOCH);
        repository.finish(first, "READY", null, 0, null, Instant.EPOCH, 3);
        assertEquals("PENDING", documents.find(id, null, false).orElseThrow().metadata().indexStatus());
        assertNull(documents.find(id, null, false).orElseThrow().metadata().pageCount());
        var second = repository.claim(Instant.EPOCH, Duration.ofSeconds(10));
        assertNotNull(second);
        var third = repository.claim(Instant.EPOCH.plusSeconds(10), Duration.ofSeconds(10));
        assertNotNull(third);
        repository.finish(second, "READY", null, 0, null, Instant.EPOCH, 3);
        assertEquals("PROCESSING", documents.find(id, null, false).orElseThrow().metadata().indexStatus());
        assertNull(documents.find(id, null, false).orElseThrow().metadata().pageCount());
        repository.finish(third, "READY", null, 0, null, Instant.EPOCH, 3);
        assertEquals("READY", documents.find(id, null, false).orElseThrow().metadata().indexStatus());
        assertEquals(3, documents.find(id, null, false).orElseThrow().metadata().pageCount());
    }

    // 전송 중 삭제된 문서는 이전 성공으로 복원되지 않고 외부·파일 정리를 완료한 뒤 상태를 제공한다.
    @Test
    void preservesDeletionAndRecordsCleanupCompletion() {
        var first = repository.claim(Instant.EPOCH, Duration.ofSeconds(10));
        documents.markDeleted(id, Instant.EPOCH);
        repository.finish(first, "READY", null, 0, null, Instant.EPOCH, 3);
        assertTrue(documents.find(id, null, false).orElseThrow().metadata().cleanupPending());
        assertNull(documents.find(id, null, false).orElseThrow().metadata().pageCount());
        var deletion = repository.claim(Instant.EPOCH, Duration.ofSeconds(10));
        assertNotNull(deletion);
        assertTrue(deletion.deleted());
        repository.finish(deletion, "READY", null, 0, Instant.EPOCH.plusSeconds(60), Instant.EPOCH, null);
        assertFalse(documents.find(id, null, false).orElseThrow().metadata().cleanupPending());
        assertTrue(documents.find(id, Long.MAX_VALUE, false).isEmpty());
    }
}

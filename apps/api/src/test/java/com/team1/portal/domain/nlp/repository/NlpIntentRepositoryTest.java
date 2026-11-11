package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class NlpIntentRepositoryTest {
    @Autowired
    private NlpIntentRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    // 복수 사업을 묶어도 의도·예시 수가 중복되지 않고 비활성·빈 예시·페이지 경계를 보존한다.
    @Test
    void readsScopedIntentsAndStableExamplePages() {
        String key = UUID.randomUUID().toString();
        long firstBusiness = jdbc.queryForObject(
                "INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, key + "-1"
        );
        long secondBusiness = jdbc.queryForObject(
                "INSERT INTO businesses (name, is_active) VALUES (?, false) RETURNING id", Long.class, key + "-2"
        );
        long intentId = insertScreenIntent(key, "SELECTED", false);
        long emptyId = insertScreenIntent(key + "-empty", "ALL", true);
        jdbc.update("INSERT INTO nlp_intent_businesses (intent_id, business_id) VALUES (?, ?), (?, ?)",
                intentId, firstBusiness, intentId, secondBusiness);
        jdbc.update("""
                INSERT INTO nlp_intent_examples (intent_id, example, created_at)
                VALUES (?, '예시 1', now()), (?, '예시 2', now())
                """, intentId, intentId);
        int offset = jdbc.queryForObject("SELECT count(*) FROM nlp_intents WHERE id < ?", Integer.class, intentId);

        var page = repository.findAll(new NlpPageQuery(offset, 1));
        var item = page.items().getFirst();
        assertEquals("" + intentId, item.id());
        assertFalse(item.active());
        assertEquals("SELECTED", item.businessScope());
        assertEquals(2, item.exampleCount());
        assertEquals("SCREEN", item.target().type());
        assertEquals("/my-tasks", item.target().path());
        assertNull(item.target().qaId());
        assertNull(item.target().documentId());
        assertEquals(List.of("" + firstBusiness, "" + secondBusiness),
                item.businesses().stream().map(business -> business.id()).toList());
        assertFalse(item.businesses().getLast().active());

        var first = repository.findExamples(intentId, new NlpPageQuery(0, 1)).orElseThrow();
        var second = repository.findExamples(intentId, new NlpPageQuery(1, 1)).orElseThrow();
        assertEquals("예시 1", first.items().getFirst().example());
        assertEquals("예시 2", second.items().getFirst().example());
        assertEquals(2, first.totalElements());
        assertEquals(2, first.totalPages());
        var outside = repository.findExamples(intentId, new NlpPageQuery(5, 1)).orElseThrow();
        assertTrue(outside.items().isEmpty());
        assertEquals(2, outside.totalElements());
        var empty = repository.findExamples(emptyId, new NlpPageQuery(0, 20)).orElseThrow();
        assertTrue(empty.items().isEmpty());
        assertEquals(0, empty.totalElements());
        long missing = jdbc.queryForObject("SELECT max(id) + 1 FROM nlp_intents", Long.class);
        assertTrue(repository.findExamples(missing, new NlpPageQuery(0, 20)).isEmpty());
    }

    // 실제 등록 쿼리로 공개 사업·초기 예시와 키를 보존한다.
    @Test
    void createsIntentWithBusinessesAndExamples() {
        String key = UUID.randomUUID().toString();
        long business = jdbc.queryForObject(
                "INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, key
        );
        var request = new com.team1.portal.domain.nlp.dto.NlpIntentCreateRequest(
                1L, key, "시험", "SELECTED", List.of(Long.toString(business)),
                "SCREEN", null, null, "/my-tasks", true, List.of("질문 1", "질문 2")
        );
        assertTrue(repository.businessesExist(List.of(business)));
        long id = repository.create(request, List.of(business), java.time.Instant.now());
        assertTrue(repository.keyExists(key));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM nlp_intent_businesses WHERE intent_id = ? AND business_id = ?",
                Integer.class, id, business
        ));
        assertEquals(List.of("질문 1", "질문 2"), repository.findExamples(id, new NlpPageQuery(0, 20))
                .orElseThrow().items().stream().map(item -> item.example()).toList());
        jdbc.update("UPDATE businesses SET is_active = false WHERE id = ?", business);
        assertFalse(repository.businessesExist(List.of(business)));
    }

    // 기존 운영 지식과 충돌하지 않는 화면 의도만 만들어 시험 후 롤백한다.
    private long insertScreenIntent(
            String key, // 고유 의도 키
            String scope, // 공통 또는 지정 사업 공개
            boolean active // 의도 활성 상태
    ) {
        return jdbc.queryForObject("""
                INSERT INTO nlp_intents (
                    intent_key, name, business_scope, target_type, screen_path, is_active, created_at, updated_at
                ) VALUES (?, '시험 의도', ?, 'SCREEN', '/my-tasks', ?, now(), now()) RETURNING id
                """, Long.class, key, scope, active);
    }
}

package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.dto.NlpIntentUpdateRequest;
import com.team1.portal.domain.nlp.dto.NlpIntentExamplesResponse.Example;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
    private BusinessRepository businesses;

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
        assertEquals(1L, businesses.countByIdInAndActiveTrue(List.of(business)));
        long id = repository.create(request, List.of(business), java.time.Instant.now());
        assertTrue(repository.keyExists(key));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM nlp_intent_businesses WHERE intent_id = ? AND business_id = ?",
                Integer.class, id, business
        ));
        assertEquals(List.of("질문 1", "질문 2"), repository.findExamples(id, new NlpPageQuery(0, 20))
                .orElseThrow().items().stream().map(item -> item.example()).toList());
        jdbc.update("UPDATE businesses SET is_active = false WHERE id = ?", business);
        assertEquals(0L, businesses.countByIdInAndActiveTrue(List.of(business)));
    }

    // 실제 수정은 공개 사업을 교체하되 예시 ID·원문과 생성 시각을 보존한다.
    @Test
    void updatesStateWithoutReplacingExamples() {
        String key = UUID.randomUUID().toString();
        long business = jdbc.queryForObject(
                "INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, key
        );
        long id = insertScreenIntent(key, "ALL", true);
        long example = jdbc.queryForObject("""
                INSERT INTO nlp_intent_examples (intent_id, example, created_at)
                VALUES (?, '보존할 질문', now()) RETURNING id
                """, Long.class, id);
        var createdAt = jdbc.queryForObject("SELECT created_at FROM nlp_intents WHERE id = ?",
                java.sql.Timestamp.class, id);
        var after = new NlpIntentRepository.IntentState(
                key + "-new", "변경", "SELECTED", List.of(business), "SCREEN", null, null, "/new", false
        );
        repository.update(id, after, java.time.Instant.parse("2026-11-11T00:00:00Z"));
        assertEquals(after, repository.findState(id).orElseThrow());
        assertFalse(repository.keyExistsExcept(after.intentKey(), id));
        assertTrue(repository.keyExistsExcept(after.intentKey(), id + 1));
        var examples = repository.findExamples(id, new NlpPageQuery(0, 20)).orElseThrow();
        assertEquals(List.of(new com.team1.portal.domain.nlp.dto.NlpIntentExamplesResponse.Example(
                Long.toString(example), "보존할 질문"
        )), examples.items());
        assertEquals(createdAt, jdbc.queryForObject("SELECT created_at FROM nlp_intents WHERE id = ?",
                java.sql.Timestamp.class, id));
        var all = new NlpIntentRepository.IntentState(
                key, "시험", "ALL", List.of(), "SCREEN", null, null, "/my-tasks", true
        );
        repository.update(id, all, java.time.Instant.now());
        assertEquals(all, repository.findState(id).orElseThrow());
        long missing = jdbc.queryForObject("SELECT max(id) + 1 FROM nlp_intents", Long.class);
        assertTrue(repository.findState(missing).isEmpty());
    }

    // 원문 맞바꾸기·신규·제거를 함께 저장해도 기존 ID·생성 시각과 다른 의도는 보존한다.
    @Test
    void replacesExamplesPreservingIdentityAndCreationTime() {
        String key = UUID.randomUUID().toString();
        long id = insertScreenIntent(key, "ALL", true);
        long other = insertScreenIntent(key + "-other", "ALL", true);
        Instant created = Instant.parse("2026-11-01T00:00:00Z");
        for (String text : List.of("하나", "둘", "제거", "유지")) {
            jdbc.update("INSERT INTO nlp_intent_examples (intent_id, example, created_at) VALUES (?, ?, ?)",
                    id, text, java.sql.Timestamp.from(created));
        }
        jdbc.update("INSERT INTO nlp_intent_examples (intent_id, example, created_at) VALUES (?, '다른 의도', now())", other);
        var before = repository.findAllExamples(id);
        String first = before.get(0).id();
        String second = before.get(1).id();
        String removed = before.get(2).id();
        String unchanged = before.get(3).id();
        Instant now = Instant.parse("2026-11-11T00:00:00Z");
        var saved = repository.replaceExamples(id, before, List.of(
                new NlpIntentUpdateRequest.Example(first, "둘"),
                new NlpIntentUpdateRequest.Example(second, "하나"),
                new NlpIntentUpdateRequest.Example(unchanged, "유지"),
                new NlpIntentUpdateRequest.Example(null, "신규"),
                new NlpIntentUpdateRequest.Example(null, "신규 2")
        ), now);
        assertEquals(new Example(first, "둘"), saved.get(0));
        assertEquals(new Example(second, "하나"), saved.get(1));
        assertEquals(new Example(unchanged, "유지"), saved.get(2));
        assertEquals(5, saved.size());
        assertEquals("신규", saved.get(3).example());
        assertEquals("신규 2", saved.get(4).example());
        assertFalse(before.stream().anyMatch(example -> example.id().equals(saved.get(3).id())));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM nlp_intent_examples WHERE id = ?",
                Integer.class, Long.valueOf(removed)));
        for (var example : saved) {
            assertEquals(List.of(first, second, unchanged).contains(example.id()) ? created : now, jdbc.queryForObject(
                    "SELECT created_at FROM nlp_intent_examples WHERE id = ?",
                    java.sql.Timestamp.class, Long.valueOf(example.id())).toInstant());
        }
        assertEquals(List.of("다른 의도"), repository.findAllExamples(other).stream().map(Example::example).toList());
        assertTrue(repository.hasExamplesOutside(id));
        assertTrue(repository.replaceExamples(id, saved, List.of(), now).isEmpty());
    }

    // 자기 예시는 제외하고 다른 활성 의도에 실제 예시가 있을 때만 제거를 허용한다.
    @ParameterizedTest
    @CsvSource({"false,false,false", "false,true,false", "true,false,false", "true,true,true"})
    void checksExamplesOnlyInOtherActiveIntents(boolean active, boolean hasExample, boolean expected) {
        // 기존 운영 데이터는 시험 트랜잭션 안에서만 비활성화하고 종료 후 롤백한다.
        jdbc.update("UPDATE nlp_intents SET is_active = false");
        String key = UUID.randomUUID().toString();
        long current = insertScreenIntent(key, "ALL", true);
        long other = insertScreenIntent(key + "-other", "ALL", active);
        jdbc.update("""
                INSERT INTO nlp_intent_examples (intent_id, example, created_at)
                VALUES (?, '현재 의도의 예시', now())
                """, current);
        if (hasExample) {
            jdbc.update("""
                    INSERT INTO nlp_intent_examples (intent_id, example, created_at)
                    VALUES (?, '다른 의도의 예시', now())
                    """, other);
        }
        assertEquals(expected, repository.hasExamplesOutside(current));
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

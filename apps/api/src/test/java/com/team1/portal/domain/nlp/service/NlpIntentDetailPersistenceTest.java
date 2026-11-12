package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.repository.NlpIntentRepository;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest
class NlpIntentDetailPersistenceTest {
    @Autowired
    private NlpIntentService service;

    @Autowired
    private NlpKnowledgeStateRepository knowledge;

    @MockitoSpyBean
    private NlpIntentRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactions;

    // 판 조회 후 다른 트랜잭션이 커밋해도 의도·전체 예시는 처음 스냅샷을 유지한다.
    @Test
    void readsOneSnapshotAcrossConcurrentCommit() {
        var writer = new TransactionTemplate(transactions);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        String key = UUID.randomUUID().toString();
        long id = writer.execute(status -> {
            long created = jdbc.queryForObject("""
                    INSERT INTO nlp_intents (intent_key, name, business_scope, target_type,
                        screen_path, is_active, created_at, updated_at)
                    VALUES (?, '이전', 'ALL', 'SCREEN', '/before', false, now(), now()) RETURNING id
                    """, Long.class, key);
            for (int index = 1; index <= 105; index++) {
                jdbc.update("""
                        INSERT INTO nlp_intent_examples (intent_id, example, created_at)
                        VALUES (?, ?, now())
                        """, created, "질문 " + index);
            }
            return created;
        });
        try {
            var changed = new AtomicBoolean();
            doAnswer(invocation -> {
                // 전역 지식 판은 건드리지 않고 이 시험의 원본만 별도 트랜잭션에서 변경한다.
                if (changed.compareAndSet(false, true)) {
                    writer.executeWithoutResult(status -> {
                        jdbc.update("UPDATE nlp_intents SET name = '이후', screen_path = '/after' WHERE id = ?", id);
                        jdbc.update("DELETE FROM nlp_intent_examples WHERE intent_id = ?", id);
                        jdbc.update("""
                                INSERT INTO nlp_intent_examples (intent_id, example, created_at)
                                VALUES (?, '이후 질문', now())
                                """, id);
                    });
                }
                return invocation.callRealMethod();
            }).when(repository).findState(id);
            long revision = knowledge.find().revision();
            var detail = service.detail(admin(), Long.toString(id));
            assertTrue(changed.get());
            assertEquals(revision, detail.revision());
            assertEquals("이전", detail.name());
            assertEquals("/before", detail.path());
            assertFalse(detail.active());
            assertTrue(detail.businessIds().isEmpty());
            assertEquals(105, detail.examples().size());
            assertEquals("질문 105", detail.examples().getLast().example());
            assertEquals("이후", jdbc.queryForObject("SELECT name FROM nlp_intents WHERE id = ?", String.class, id));
            assertEquals("이후 질문", jdbc.queryForObject(
                    "SELECT example FROM nlp_intent_examples WHERE intent_id = ?", String.class, id
            ));
        } finally {
            writer.executeWithoutResult(status -> {
                jdbc.update("DELETE FROM nlp_intent_examples WHERE intent_id = ?", id);
                jdbc.update("DELETE FROM nlp_intents WHERE id = ?", id);
            });
        }
    }

    // 지식 편집 상세를 읽을 실제 관리자 정보를 구성한다.
    private AuthResponse.UserInfo admin() {
        return new AuthResponse.UserInfo(
                "1", "test@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );
    }
}

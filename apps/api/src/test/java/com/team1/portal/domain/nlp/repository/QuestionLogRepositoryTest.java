package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.nlp.service.QuestionLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class QuestionLogRepositoryTest {
    @Autowired
    private QuestionLogRepository repository;

    @Autowired
    private QuestionLogService service;

    @Autowired
    private JdbcTemplate jdbc;

    private long userId;
    private long businessId;
    private final UUID conversationId = UUID.randomUUID();

    // 운영·시드 데이터와 겹치지 않는 사용자·사업을 만들고 시험 후 모두 롤백한다.
    @BeforeEach
    void setUp() {
        String key = "question-log-" + UUID.randomUUID();
        userId = jdbc.queryForObject("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES (?, '시험 사용자', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, key + "@example.com");
        businessId = jdbc.queryForObject("INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, key);
    }

    // 같은 대화의 질문·후보 선택·해당 없음은 원래 질문을 덮어쓰지 않고 구분해서 보관한다.
    @Test
    void appendsNotificationsWithoutOverwritingQuestion() {
        for (var type : QuestionLogRepository.RequestType.values()) {
            repository.save(entry(type, "가린 질문"));
        }
        var types = jdbc.queryForList("""
                SELECT request_type FROM question_logs
                WHERE user_id = ? AND business_id = ? AND conversation_id = ? ORDER BY id
                """, String.class, userId, businessId, conversationId);

        assertEquals(List.of("QUESTION", "CANDIDATE_SELECTED", "NONE_SELECTED"), types);
    }

    // 같은 시각의 기록도 ID로 정렬하고 페이지 밖 조회에서도 전체 건수를 보존한다.
    @Test
    void listsStablePagesWithBusinessFilter() {
        for (var type : QuestionLogRepository.RequestType.values()) {
            repository.save(entry(type, "가린 질문"));
        }
        var first = repository.findAll(new QuestionLogQuery("" + businessId, null, null, null, 0, 2));
        var second = repository.findAll(new QuestionLogQuery("" + businessId, null, null, null, 1, 2));
        var outside = repository.findAll(new QuestionLogQuery("" + businessId, null, null, null, 9, 2));

        assertEquals(List.of("NONE_SELECTED", "CANDIDATE_SELECTED"), first.items().stream()
                .map(value -> value.requestType()).toList());
        assertEquals("QUESTION", second.items().getFirst().requestType());
        assertEquals(3, first.totalElements());
        assertEquals(2, first.totalPages());
        assertTrue(outside.items().isEmpty());
        assertEquals(3, outside.totalElements());
    }

    // 결과·요청 종류를 함께 필터링하고 다른 사업의 기록은 섞지 않는다.
    @Test
    void filtersStatusAndRequestTypeWithoutMixingBusinesses() {
        repository.save(entry(QuestionLogRepository.RequestType.QUESTION, "가린 질문"));
        repository.save(entry(QuestionLogRepository.RequestType.NONE_SELECTED, "가린 질문"));
        var filtered = repository.findAll(new QuestionLogQuery("" + businessId, "no_answer", "QUESTION", null, 0, 20));
        var wrongStatus = repository.findAll(new QuestionLogQuery("" + businessId, "answered", null, null, 0, 20));
        var wrongBusiness = repository.findAll(new QuestionLogQuery("" + Long.MAX_VALUE, null, null, null, 0, 20));

        assertEquals(1, filtered.totalElements());
        assertEquals("QUESTION", filtered.items().getFirst().requestType());
        assertNull(filtered.items().getFirst().confidence());
        assertEquals("" + userId, filtered.items().getFirst().userId());
        assertTrue(wrongStatus.items().isEmpty());
        assertEquals(0, wrongBusiness.totalElements());
    }

    // 실제 DB에서 처리·중복 요청이 최초 정보와 감사 한 건만 유지한다.
    @Test
    void handlesAndReplaysWithoutChangingOriginalResult() {
        repository.save(entry(QuestionLogRepository.RequestType.QUESTION, "보존할 가린 질문"));
        long id = jdbc.queryForObject("SELECT id FROM question_logs WHERE user_id = ? AND business_id = ?",
                Long.class, userId, businessId);
        var admin = new AuthResponse.UserInfo(
                "" + userId, "test@example.com", "시험 관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );

        var snapshot = jdbc.queryForObject(
                "SELECT response_snapshot::text FROM question_logs WHERE id = ?", String.class, id
        );
        var first = service.handle(admin, "" + id);
        var replay = service.handle(admin, "" + id);

        assertEquals(first, replay);
        assertEquals("" + userId, first.handledBy());
        var row = jdbc.queryForMap("""
                SELECT status, masked_query, response_snapshot::text AS snapshot FROM question_logs WHERE id = ?
                """, id);
        assertEquals("no_answer", row.get("status"));
        assertEquals("보존할 가린 질문", row.get("masked_query"));
        assertEquals(snapshot, row.get("snapshot"));
        assertEquals(1L, jdbc.queryForObject("""
                SELECT count(*) FROM audit_logs
                WHERE target_type = 'QUESTION_LOG' AND target_id = ? AND action = 'HANDLE_QUESTION'
                """, Long.class, id));
        var pending = repository.findAll(new QuestionLogQuery("" + businessId, null, null, false, 0, 20));
        var handled = repository.findAll(new QuestionLogQuery("" + businessId, null, null, true, 0, 20));
        assertTrue(pending.items().isEmpty());
        assertEquals(first.handledBy(), handled.items().getFirst().handledBy());
        assertEquals(first.handledAt(), handled.items().getFirst().handledAt());
    }

    // DB도 처리자만 있고 처리 시각이 없는 불완전한 상태를 거부한다.
    @Test
    void rejectsPartialHandlingMetadata() {
        repository.save(entry(QuestionLogRepository.RequestType.QUESTION, "가린 질문"));

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "UPDATE question_logs SET handled_by = ? WHERE user_id = ? AND business_id = ?",
                userId, userId, businessId
        ));
    }

    // 마스킹 질문을 빈 값으로 우회 저장하려 하면 DB에서도 거부한다.
    @Test
    void rejectsBlankMaskedQuery() {
        assertThrows(DataIntegrityViolationException.class,
                () -> repository.save(entry(QuestionLogRepository.RequestType.QUESTION, " ")));
    }

    // 범위 밖 사용자 참조는 외래 키가 거부한다.
    @Test
    void rejectsMissingUserReference() {
        var valid = entry(QuestionLogRepository.RequestType.QUESTION, "가린 질문");
        var missingUser = new QuestionLogRepository.Entry(
                Long.MAX_VALUE, valid.businessId(), valid.conversationId(), valid.requestType(), valid.maskedQuery(),
                valid.status(), valid.intentKey(), valid.confidence(), valid.contextUsed(),
                valid.responseSnapshot(), valid.intentsSnapshot(), valid.createdAt()
        );

        assertThrows(DataIntegrityViolationException.class, () -> repository.save(missingUser));
    }

    // 저장 구조 시험용으로 원문 없는 최소 기록을 구성한다.
    // 통계는 기간 [from, to)·사업 안의 일반 질문만 결과별로 세고 선택 알림은 따로 센다.
    @Test
    void aggregatesStatsWithinPeriodAndBusiness() {
        var at = Instant.parse("2026-11-11T00:00:00Z");
        save(QuestionLogRepository.RequestType.QUESTION, "연차 질문", "answered", "stats_intent_" + businessId, at);
        save(QuestionLogRepository.RequestType.QUESTION, "연차 질문2", "answered", "stats_intent_" + businessId, at);
        save(QuestionLogRepository.RequestType.QUESTION, "모호한 질문", "clarify", null, at);
        save(QuestionLogRepository.RequestType.CANDIDATE_SELECTED, "모호한 질문", "answered", null, at);
        save(QuestionLogRepository.RequestType.QUESTION, "없는 질문", "no_answer", null, at);
        save(QuestionLogRepository.RequestType.QUESTION, "없는 질문", "no_answer", null, at.plusSeconds(60));
        save(QuestionLogRepository.RequestType.NONE_SELECTED, "없는 질문", "no_answer", null, at);
        save(QuestionLogRepository.RequestType.QUESTION, "기간 밖", "no_answer", null, at.minusSeconds(1));
        save(QuestionLogRepository.RequestType.QUESTION, "끝 경계", "no_answer", null, at.plusSeconds(3600));

        var stats = repository.stats(businessId, at, at.plusSeconds(3600));

        assertEquals(new com.team1.portal.domain.nlp.dto.QuestionStatsResponse.Counts(5, 2, 1, 2, 0, 1, 1),
                stats.counts());
        assertEquals(1, stats.topIntents().size());
        assertEquals("stats_intent_" + businessId, stats.topIntents().getFirst().intentKey());
        assertNull(stats.topIntents().getFirst().name());
        assertEquals(2, stats.topIntents().getFirst().count());
        assertEquals("없는 질문", stats.topNoAnswer().getFirst().maskedQuery());
        assertEquals(2, stats.topNoAnswer().getFirst().count());
        assertEquals(at.plusSeconds(60), stats.topNoAnswer().getFirst().lastAskedAt());
        assertEquals(0, repository.stats(businessId + 1_000_000, at, at.plusSeconds(3600)).counts().questions());
    }

    private void save(QuestionLogRepository.RequestType type, String query, String status, String intent, Instant at) {
        repository.save(new QuestionLogRepository.Entry(
                userId, businessId, conversationId, type, query, status, intent, null, false,
                "{}", "[]", at
        ));
    }

    private QuestionLogRepository.Entry entry(QuestionLogRepository.RequestType type, String maskedQuery) {
        return new QuestionLogRepository.Entry(
                userId, businessId, conversationId, type, maskedQuery, "no_answer", null, null, false,
                "{\"status\":\"no_answer\"}", "[]", Instant.parse("2026-11-11T00:00:00Z")
        );
    }
}

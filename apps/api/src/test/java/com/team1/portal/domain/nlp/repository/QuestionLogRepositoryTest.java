package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.nlp.dto.QuestionResponse;
import com.team1.portal.domain.nlp.service.QuestionLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

    // 실제 DB에 마스킹 질문·현재 대화·상태와 JSONB 스냅샷을 함께 저장한다.
    @Test
    void persistsMaskedQuestionAndJsonSnapshots() {
        var result = new NlpAskResponse("no_answer", null, List.of(), null, 0.2, List.of(),
                new NlpAskResponse.Guide("rephrase", "다시 말씀해 주세요"), "현재 [개인정보] 질문", false);
        var response = new QuestionResponse(conversationId, "no_answer", null, List.of(),
                new QuestionResponse.Guide("rephrase", "다시 말씀해 주세요"), false);

        service.record(
                userId, businessId, conversationId, QuestionLogRepository.RequestType.QUESTION, result, response
        );
        var row = jdbc.queryForMap("""
                SELECT masked_query, status, conversation_id, request_type, confidence,
                    response_snapshot ->> 'status' AS snapshot_status,
                    response_snapshot -> 'guide' ->> 'kind' AS guide_kind,
                    jsonb_typeof(intents_snapshot) AS intents_type, created_at
                FROM question_logs WHERE user_id = ? AND business_id = ?
                """, userId, businessId);

        assertEquals("현재 [개인정보] 질문", row.get("masked_query"));
        assertEquals("no_answer", row.get("status"));
        assertEquals(conversationId, row.get("conversation_id"));
        assertEquals("QUESTION", row.get("request_type"));
        assertEquals(0.2, row.get("confidence"));
        assertEquals("no_answer", row.get("snapshot_status"));
        assertEquals("rephrase", row.get("guide_kind"));
        assertEquals("array", row.get("intents_type"));
        assertNotNull(row.get("created_at"));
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

    // 처리 여부와 관계없이 기록을 제거하고 감사에는 삭제 메타데이터만 보존한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletesRecordAndRetainsMetadataOnlyAudit(boolean handled) {
        repository.save(entry(QuestionLogRepository.RequestType.QUESTION, "삭제할 가린 질문"));
        long id = jdbc.queryForObject("SELECT id FROM question_logs WHERE user_id = ? AND business_id = ?",
                Long.class, userId, businessId);
        var admin = new AuthResponse.UserInfo(
                "" + userId, "test@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );
        if (handled) {
            service.handle(admin, "" + id);
        }

        service.delete(admin, "" + id);

        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM question_logs WHERE id = ?", Long.class, id));
        var audit = jdbc.queryForMap("""
                SELECT actor_id, before_data, after_data, created_at FROM audit_logs
                WHERE target_type = 'QUESTION_LOG' AND target_id = ? AND action = 'DELETE_QUESTION'
                """, id);
        assertEquals(userId, audit.get("actor_id"));
        assertNull(audit.get("before_data"));
        assertNull(audit.get("after_data"));
        assertNotNull(audit.get("created_at"));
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
    private QuestionLogRepository.Entry entry(QuestionLogRepository.RequestType type, String maskedQuery) {
        return new QuestionLogRepository.Entry(
                userId, businessId, conversationId, type, maskedQuery, "no_answer", null, null, false,
                "{\"status\":\"no_answer\"}", "[]", Instant.parse("2026-11-11T00:00:00Z")
        );
    }
}

package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.nlp.dto.QuestionResponse;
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
        var first = repository.findAll(new QuestionLogQuery("" + businessId, null, null, 0, 2));
        var second = repository.findAll(new QuestionLogQuery("" + businessId, null, null, 1, 2));
        var outside = repository.findAll(new QuestionLogQuery("" + businessId, null, null, 9, 2));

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
        var filtered = repository.findAll(new QuestionLogQuery("" + businessId, "no_answer", "QUESTION", 0, 20));
        var wrongStatus = repository.findAll(new QuestionLogQuery("" + businessId, "answered", null, 0, 20));
        var wrongBusiness = repository.findAll(new QuestionLogQuery("" + Long.MAX_VALUE, null, null, 0, 20));

        assertEquals(1, filtered.totalElements());
        assertEquals("QUESTION", filtered.items().getFirst().requestType());
        assertNull(filtered.items().getFirst().confidence());
        assertEquals("" + userId, filtered.items().getFirst().userId());
        assertTrue(wrongStatus.items().isEmpty());
        assertEquals(0, wrongBusiness.totalElements());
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

package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.nlp.dto.QuestionLogResponse;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.nlp.dto.QuestionResponse;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QuestionLogServiceTest {
    private final QuestionLogRepository repository = mock(QuestionLogRepository.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Instant now = Instant.parse("2026-11-11T00:00:00Z");
    private final QuestionLogService service = new QuestionLogService(
            repository, mapper, Clock.fixed(now, ZoneOffset.UTC)
    );
    private final UUID conversationId = UUID.fromString("66e8a852-59e5-4681-b681-36c43d267ee8");

    // 관리자는 필터를 그대로 전달해 저장된 기록을 조회한다.
    @Test
    void listsQuestionLogsForAdmin() {
        var query = new QuestionLogQuery("2", "no_answer", "QUESTION", 0, 20);
        var expected = new QuestionLogResponse(List.of(), 0, 20, 0, 0);
        when(repository.findAll(query)).thenReturn(expected);

        assertSame(expected, service.list(user(UserStatus.ACTIVE, UserRoleType.ADMIN), query));
        verify(repository).findAll(query);
    }

    // 리더·담당자·열람 전용은 관리자 기록에 접근할 수 없다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"ASSIGNEE", "LEADER", "VIEWER"})
    void rejectsNonAdminLogAccess(UserRoleType role) {
        var exception = assertThrows(BusinessException.class,
                () -> service.list(user(UserStatus.ACTIVE, role), new QuestionLogQuery(null, null, null, null, null)));

        assertEquals(ErrorCode.ACCESS_DENIED, exception.getErrorCode());
        verifyNoInteractions(repository);
    }

    // 관리자 역할이 있어도 승인 대기·비활성 상태이면 조회하지 않는다.
    @ParameterizedTest
    @CsvSource({"PENDING, APPROVAL_REQUIRED", "INACTIVE, ACCOUNT_INACTIVE"})
    void rejectsUnavailableAdmin(UserStatus status, ErrorCode code) {
        var exception = assertThrows(BusinessException.class,
                () -> service.list(user(status, UserRoleType.ADMIN), new QuestionLogQuery(null, null, null, null, null)));

        assertEquals(code, exception.getErrorCode());
        verifyNoInteractions(repository);
    }

    // 세션 사용자 누락은 기록 조회 전에 거부한다.
    @Test
    void rejectsMissingReader() {
        var exception = assertThrows(BusinessException.class,
                () -> service.list(null, new QuestionLogQuery(null, null, null, null, null)));

        assertEquals(ErrorCode.UNAUTHENTICATED, exception.getErrorCode());
        verifyNoInteractions(repository);
    }

    // 숫자 범위를 넘는 사업·페이지는 DB에 전달하지 않는다.
    @ParameterizedTest
    @CsvSource({"999999999999999999999, 0, businessId", "1, 2147483647, page"})
    void rejectsOverflowFilters(String businessId, int page, String field) {
        var exception = assertThrows(BusinessException.class,
                () -> service.list(user(UserStatus.ACTIVE, UserRoleType.ADMIN),
                        new QuestionLogQuery(businessId, null, null, page, 100)));

        assertEquals(ErrorCode.VALIDATION_ERROR, exception.getErrorCode());
        assertEquals(field, exception.getFieldErrors().getFirst().field());
        verifyNoInteractions(repository);
    }

    // 모든 결과 상태에서 현재 마스킹 질문·실제 응답·당시 의도 순위를 함께 보관한다.
    @ParameterizedTest
    @ValueSource(strings = {"answered", "clarify", "no_answer", "pii_warning"})
    void recordsMaskedCurrentQuestionAndResponse(String status) {
        var response = response(status);
        boolean privacyWarning = "pii_warning".equals(status);
        var intents = privacyWarning ? List.<NlpAskResponse.IntentRank>of()
                : List.of(new NlpAskResponse.IntentRank("intent-1", "의도", 0.7));
        String intent = "answered".equals(status) ? "intent-1" : null;
        Double confidence = privacyWarning ? null : 0.7;
        var result = new NlpAskResponse(
                status, null, List.of(), intent, confidence, intents,
                null, "현재 [개인정보] 질문", "clarify".equals(status)
        );

        service.record(1L, 2L, conversationId, QuestionLogRepository.RequestType.QUESTION, result, response);
        var entry = ArgumentCaptor.forClass(QuestionLogRepository.Entry.class);
        verify(repository).save(entry.capture());
        var saved = entry.getValue();

        assertEquals("현재 [개인정보] 질문", saved.maskedQuery());
        assertEquals(status, saved.status());
        assertEquals(1L, saved.userId());
        assertEquals(2L, saved.businessId());
        assertEquals(conversationId, saved.conversationId());
        assertEquals(QuestionLogRepository.RequestType.QUESTION, saved.requestType());
        assertEquals(intent, saved.intentKey());
        assertEquals(confidence, saved.confidence());
        assertEquals(now, saved.createdAt());
        assertEquals(mapper.readTree(mapper.writeValueAsString(response)), mapper.readTree(saved.responseSnapshot()));
        assertEquals(mapper.readTree(mapper.writeValueAsString(intents)), mapper.readTree(saved.intentsSnapshot()));
        assertFalse(mapper.readTree(saved.responseSnapshot()).has("query"));
        assertFalse(mapper.readTree(saved.responseSnapshot()).has("masked_query"));
    }

    // 선택 알림은 일반 질문과 구분하고 빈 답변을 임의로 만들어 저장하지 않는다.
    @Test
    void recordsCandidateNotificationWithoutInventingSelectedEvidence() {
        var result = new NlpAskResponse("answered", null, List.of(), null, null, List.of(),
                new NlpAskResponse.Guide("more", "더 물어보세요"), "가린 질문", false);
        var response = new QuestionResponse(conversationId, "answered", null, List.of(),
                new QuestionResponse.Guide("more", "더 물어보세요"), false);

        service.record(1L, 2L, conversationId, QuestionLogRepository.RequestType.CANDIDATE_SELECTED, result, response);
        var entry = ArgumentCaptor.forClass(QuestionLogRepository.Entry.class);
        verify(repository).save(entry.capture());

        assertEquals(QuestionLogRepository.RequestType.CANDIDATE_SELECTED, entry.getValue().requestType());
        assertNull(entry.getValue().confidence());
        assertNull(entry.getValue().intentKey());
        assertTrue(mapper.readTree(entry.getValue().responseSnapshot()).get("answer").isNull());
    }

    // 저장용 마스킹 질문이 없으면 다른 값으로 대체하지 않고 저장 전에 거부한다.
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\n"})
    void rejectsMissingMaskedQuery(String maskedQuery) {
        var result = new NlpAskResponse("no_answer", null, List.of(), null, null, List.of(), null, maskedQuery, false);

        var exception = assertThrows(BusinessException.class, () -> service.record(
                1L, 2L, conversationId, QuestionLogRepository.RequestType.QUESTION, result, response("no_answer")
        ));

        assertEquals(ErrorCode.NLP_BAD_RESPONSE, exception.getErrorCode());
        verifyNoInteractions(repository);
    }

    // 비정상 점수는 DB 오류로 바뀌기 전에 외부 응답 오류로 처리한다.
    @ParameterizedTest
    @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, -1.1, 1.1})
    void rejectsInvalidConfidence(double confidence) {
        var result = new NlpAskResponse(
                "no_answer", null, List.of(), null, confidence, List.of(), null, "가린 질문", false
        );

        var exception = assertThrows(BusinessException.class, () -> service.record(
                1L, 2L, conversationId, QuestionLogRepository.RequestType.QUESTION, result, response("no_answer")
        ));

        assertEquals(ErrorCode.NLP_BAD_RESPONSE, exception.getErrorCode());
        verifyNoInteractions(repository);
    }

    // 상태와 실제 역할이 있는 조회 사용자를 만든다.
    private AuthResponse.UserInfo user(UserStatus status, UserRoleType role) {
        return new AuthResponse.UserInfo(
                "1", "test@example.com", "시험", status, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null))
        );
    }

    // 저장 대상은 화면에 반환한 구조이며 질문 원문을 받을 필드가 없다.
    private QuestionResponse response(String status) {
        var evidence = new QuestionResponse.Evidence(
                "SCREEN", "화면", null, null, null, null, null, "/my-tasks", null
        );
        return new QuestionResponse(
                conversationId, status, "answered".equals(status) ? evidence : null,
                "clarify".equals(status) ? List.of(evidence) : List.of(), null, "clarify".equals(status)
        );
    }
}

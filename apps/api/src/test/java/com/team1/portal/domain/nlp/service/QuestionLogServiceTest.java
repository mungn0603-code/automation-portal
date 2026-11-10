package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.nlp.dto.QuestionResponse;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.user.entity.User;
import java.util.Optional;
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
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Instant now = Instant.parse("2026-11-11T00:00:00Z");
    private final QuestionLogService service = new QuestionLogService(
            repository, mapper, Clock.fixed(now, ZoneOffset.UTC), audits, users
    );
    private final UUID conversationId = UUID.fromString("66e8a852-59e5-4681-b681-36c43d267ee8");

    // 리더·담당자·열람 전용은 관리자 기록에 접근할 수 없다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"ASSIGNEE", "LEADER", "VIEWER"})
    void rejectsNonAdminLogAccess(UserRoleType role) {
        var exception = assertThrows(BusinessException.class,
                () -> service.list(user(UserStatus.ACTIVE, role), new QuestionLogQuery(null, null, null, null, null, null)));

        assertEquals(ErrorCode.ACCESS_DENIED, exception.getErrorCode());
        verifyNoInteractions(repository);
    }

    // 관리자 역할이 있어도 승인 대기·비활성 상태이면 조회하지 않는다.
    @ParameterizedTest
    @CsvSource({"PENDING, APPROVAL_REQUIRED", "INACTIVE, ACCOUNT_INACTIVE"})
    void rejectsUnavailableAdmin(UserStatus status, ErrorCode code) {
        var exception = assertThrows(BusinessException.class,
                () -> service.list(user(status, UserRoleType.ADMIN), new QuestionLogQuery(null, null, null, null, null, null)));

        assertEquals(code, exception.getErrorCode());
        verifyNoInteractions(repository);
    }

    // 세션 사용자 누락은 기록 조회 전에 거부한다.
    @Test
    void rejectsMissingReader() {
        var exception = assertThrows(BusinessException.class,
                () -> service.list(null, new QuestionLogQuery(null, null, null, null, null, null)));

        assertEquals(ErrorCode.UNAUTHENTICATED, exception.getErrorCode());
        verifyNoInteractions(repository);
    }

    // 숫자 범위를 넘는 사업·페이지는 DB에 전달하지 않는다.
    @ParameterizedTest
    @CsvSource({"999999999999999999999, 0, businessId", "1, 2147483647, page"})
    void rejectsOverflowFilters(String businessId, int page, String field) {
        var exception = assertThrows(BusinessException.class,
                () -> service.list(user(UserStatus.ACTIVE, UserRoleType.ADMIN),
                        new QuestionLogQuery(businessId, null, null, null, page, 100)));

        assertEquals(ErrorCode.VALIDATION_ERROR, exception.getErrorCode());
        assertEquals(field, exception.getFieldErrors().getFirst().field());
        verifyNoInteractions(repository);
    }

    // 최초 처리자·시각만 바꾸고 질문 내용 없는 감사 이력을 남긴다.
    @Test
    void handlesNoAnswerAndAuditsMetadata() {
        when(repository.findForUpdate(10L)).thenReturn(Optional.of(
                new QuestionLogRepository.HandlingTarget(10L, "no_answer", null, null)));
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));

        var preciseClock = Clock.fixed(Instant.parse("2026-11-11T00:00:00.123456789Z"), ZoneOffset.UTC);
        var handler = new QuestionLogService(repository, mapper, preciseClock, audits, users);
        var response = handler.handle(user(UserStatus.ACTIVE, UserRoleType.ADMIN), "10");
        var handledAt = Instant.parse("2026-11-11T00:00:00.123456Z");

        assertEquals("10", response.id());
        assertEquals("1", response.handledBy());
        assertEquals(handledAt, response.handledAt());
        verify(repository).markHandled(10L, 1L, handledAt);
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).save(audit.capture());
        assertEquals("HANDLE_QUESTION", audit.getValue().getAction());
        assertEquals("QUESTION_LOG", audit.getValue().getTargetType());
        assertEquals(10L, audit.getValue().getTargetId());
        var data = mapper.readTree(audit.getValue().getAfterData());
        assertEquals("1", data.get("handledBy").asString());
        assertFalse(data.has("maskedQuery"));
        assertFalse(data.has("query"));
    }

    // 중복 처리 요청은 최초 관리자·시각을 보존하고 쓰기·감사를 반복하지 않는다.
    @Test
    void replaysOriginalHandlingWithoutAnotherAudit() {
        var first = now.minusSeconds(60);
        when(repository.findForUpdate(10L)).thenReturn(Optional.of(
                new QuestionLogRepository.HandlingTarget(10L, "no_answer", "2", first)));

        var response = service.handle(user(UserStatus.ACTIVE, UserRoleType.ADMIN), "10");

        assertEquals("2", response.handledBy());
        assertEquals(first, response.handledAt());
        verify(repository, never()).markHandled(anyLong(), anyLong(), any());
        verifyNoInteractions(audits, users);
    }

    // 답 없음 외 결과는 처리 완료로 표시할 수 없다.
    @ParameterizedTest
    @ValueSource(strings = {"answered", "clarify", "pii_warning"})
    void rejectsHandlingOtherStatuses(String status) {
        when(repository.findForUpdate(10L)).thenReturn(Optional.of(
                new QuestionLogRepository.HandlingTarget(10L, status, null, null)));

        var exception = assertThrows(BusinessException.class,
                () -> service.handle(user(UserStatus.ACTIVE, UserRoleType.ADMIN), "10"));

        assertEquals(ErrorCode.CONFLICT, exception.getErrorCode());
        verify(repository, never()).markHandled(anyLong(), anyLong(), any());
        verifyNoInteractions(audits, users);
    }

    // 없는 기록을 처리하려 하면 쓰기 없이 404로 거부한다.
    @Test
    void rejectsMissingHandlingTarget() {
        when(repository.findForUpdate(10L)).thenReturn(Optional.empty());

        var exception = assertThrows(BusinessException.class,
                () -> service.handle(user(UserStatus.ACTIVE, UserRoleType.ADMIN), "10"));

        assertEquals(ErrorCode.NOT_FOUND, exception.getErrorCode());
        verifyNoInteractions(audits, users);
    }

    // 처리·삭제의 잘못된 기록 ID는 저장소에서 조회하지 않는다.
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"0", "01", "-1", "abc", "999999999999999999999"})
    void rejectsInvalidRecordId(String id) {
        var exception = assertThrows(BusinessException.class,
                () -> service.handle(user(UserStatus.ACTIVE, UserRoleType.ADMIN), id));

        assertEquals(ErrorCode.VALIDATION_ERROR, exception.getErrorCode());
        assertEquals("questionId", exception.getFieldErrors().getFirst().field());
        var deletion = assertThrows(BusinessException.class,
                () -> service.delete(user(UserStatus.ACTIVE, UserRoleType.ADMIN), id));
        assertEquals(ErrorCode.VALIDATION_ERROR, deletion.getErrorCode());
        assertEquals("questionId", deletion.getFieldErrors().getFirst().field());
        verifyNoInteractions(repository, audits, users);
    }

    // 관리자 화면 열람 전용도 처리 기능에서는 실제 관리자 권한을 얻지 못한다.
    @Test
    void rejectsChangesByViewerBeforeReadingTarget() {
        var exception = assertThrows(BusinessException.class,
                () -> service.handle(user(UserStatus.ACTIVE, UserRoleType.VIEWER), "10"));

        assertEquals(ErrorCode.ACCESS_DENIED, exception.getErrorCode());
        var deletion = assertThrows(BusinessException.class,
                () -> service.delete(user(UserStatus.ACTIVE, UserRoleType.VIEWER), "10"));
        assertEquals(ErrorCode.ACCESS_DENIED, deletion.getErrorCode());
        verifyNoInteractions(repository, audits, users);
    }

    // 감사 저장 실패를 정상 처리로 숨기지 않고 트랜잭션 호출자에게 전파한다.
    @ParameterizedTest
    @ValueSource(strings = {"handle", "delete"})
    void propagatesManagementAuditFailure(String operation) {
        when(repository.findForUpdate(10L)).thenReturn(Optional.of(
                new QuestionLogRepository.HandlingTarget(10L, "no_answer", null, null)));
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));
        when(audits.save(any())).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("시험 실패"));

        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class, () -> {
            if ("delete".equals(operation)) {
                service.delete(user(UserStatus.ACTIVE, UserRoleType.ADMIN), "10");
            } else {
                service.handle(user(UserStatus.ACTIVE, UserRoleType.ADMIN), "10");
            }
        });
    }

    // 원래 상태와 관계없이 한 건을 삭제하고 질문 내용 없는 감사만 남긴다.
    @ParameterizedTest
    @ValueSource(strings = {"answered", "clarify", "no_answer", "pii_warning"})
    void deletesRecordWithMetadataOnlyAudit(String status) {
        when(repository.findForUpdate(10L)).thenReturn(Optional.of(
                new QuestionLogRepository.HandlingTarget(10L, status, null, null)));
        var actor = mock(User.class);
        when(users.getReferenceById(1L)).thenReturn(actor);

        service.delete(user(UserStatus.ACTIVE, UserRoleType.ADMIN), "10");

        verify(repository).delete(10L);
        var captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).save(captured.capture());
        var audit = captured.getValue();
        assertSame(actor, audit.getActor());
        assertEquals("DELETE_QUESTION", audit.getAction());
        assertEquals("QUESTION_LOG", audit.getTargetType());
        assertEquals(10L, audit.getTargetId());
        assertEquals(now, audit.getCreatedAt());
        assertNull(audit.getBeforeData());
        assertNull(audit.getAfterData());
    }

    // 없는 기록·삭제 후 재요청은 삭제나 감사를 반복하지 않는다.
    @Test
    void rejectsDeletingMissingRecordWithoutAudit() {
        when(repository.findForUpdate(10L)).thenReturn(Optional.empty());

        var exception = assertThrows(BusinessException.class,
                () -> service.delete(user(UserStatus.ACTIVE, UserRoleType.ADMIN), "10"));

        assertEquals(ErrorCode.NOT_FOUND, exception.getErrorCode());
        verify(repository, never()).delete(anyLong());
        verifyNoInteractions(audits, users);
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

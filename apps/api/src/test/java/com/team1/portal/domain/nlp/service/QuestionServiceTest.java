package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.client.NlpAskClient;
import com.team1.portal.domain.nlp.dto.*;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeRepository;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QuestionServiceTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final NlpKnowledgeRepository knowledge = mock(NlpKnowledgeRepository.class);
    private final NlpAskClient client = mock(NlpAskClient.class);
    private final QuestionLogService logs = mock(QuestionLogService.class);
    private final QuestionService service = new QuestionService(businesses, knowledge, client, logs);
    private final UUID conversationId = UUID.fromString("66e8a852-59e5-4681-b681-36c43d267ee8");

    // 선택 사업과 서버 계산 허용 목록을 준비하고 기본 응답은 화면 근거로 둔다.
    @BeforeEach
    void setUp() {
        var business = new Business("시험 사업", 0, true);
        ReflectionTestUtils.setField(business, "id", 1L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(knowledge.findAllowedSources(1L)).thenReturn(
                new NlpKnowledgeRepository.AllowedSources(List.of("doc-1"), List.of("QA-01"))
        );
        when(client.ask(any())).thenReturn(result("answered", evidence("SCREEN", null, null, "/my-tasks"), List.of()));
    }

    // 모든 활성 역할은 공통 질문 기능을 이용하며 서버 계산 허용 목록만 NLP에 전달한다.
    @ParameterizedTest
    @EnumSource(UserRoleType.class)
    void sendsServerCalculatedPermissionsForActiveRoles(UserRoleType role) {
        var response = service.ask(user("1", UserStatus.ACTIVE, role), request("질문", conversationId));
        var sent = ArgumentCaptor.forClass(NlpAskRequest.class);
        verify(client).ask(sent.capture());

        assertEquals(List.of("doc-1"), sent.getValue().allowedDocIds());
        assertEquals(List.of("QA-01"), sent.getValue().allowedQaKeys());
        assertEquals("u1:b1:" + conversationId, sent.getValue().conversationId());
        assertEquals(conversationId, response.conversationId());
        assertEquals("/my-tasks", response.answer().path());
    }

    // 같은 공개 채팅창 ID여도 사용자나 사업이 다르면 NLP 문맥 ID가 달라진다.
    @Test
    void isolatesConversationByUserAndBusiness() {
        var other = new Business("다른 사업", 1, true);
        ReflectionTestUtils.setField(other, "id", 2L);
        when(businesses.findById(2L)).thenReturn(Optional.of(other));
        when(knowledge.findAllowedSources(2L)).thenReturn(
                new NlpKnowledgeRepository.AllowedSources(List.of(), List.of())
        );
        service.ask(user("1", UserStatus.ACTIVE, UserRoleType.ADMIN), request("질문", conversationId));
        service.ask(user("2", UserStatus.ACTIVE, UserRoleType.ADMIN), request("질문", conversationId));
        service.ask(user("1", UserStatus.ACTIVE, UserRoleType.ADMIN),
                new QuestionRequest("2", "질문", conversationId, false, false));
        var sent = ArgumentCaptor.forClass(NlpAskRequest.class);
        verify(client, times(3)).ask(sent.capture());

        assertEquals(List.of("u1:b1:" + conversationId, "u2:b1:" + conversationId, "u1:b2:" + conversationId),
                sent.getAllValues().stream().map(NlpAskRequest::conversationId).toList());
    }

    // 첫 요청에는 새 채팅창 ID를 발급하고 이어지는 요청에 사용할 수 있게 반환한다.
    @Test
    void generatesConversationIdForFirstQuestion() {
        var response = service.ask(user("1", UserStatus.ACTIVE, UserRoleType.ADMIN), request("질문", null));
        var sent = ArgumentCaptor.forClass(NlpAskRequest.class);
        verify(client).ask(sent.capture());

        assertNotNull(response.conversationId());
        assertEquals("u1:b1:" + response.conversationId(), sent.getValue().conversationId());
    }

    // 후보 선택 알림의 빈 답변과 추가 질문 안내를 그대로 유지한다.
    @Test
    void preservesCandidateSelectionNotification() {
        when(client.ask(any())).thenReturn(result("answered", null, List.of()));

        var response = service.ask(user("1", UserStatus.ACTIVE, UserRoleType.ADMIN),
                new QuestionRequest("1", "질문", conversationId, false, true));
        var sent = ArgumentCaptor.forClass(NlpAskRequest.class);
        verify(client).ask(sent.capture());

        assertTrue(sent.getValue().candidateSelected());
        assertFalse(sent.getValue().noneSelected());
        assertEquals("answered", response.status());
        assertNull(response.answer());
        assertEquals("more", response.guide().kind());
    }

    // 허용 목록이 비어도 화면 근거는 받을 수 있으며 전체 자료 허용으로 바꾸지 않는다.
    @Test
    void preservesEmptyAllowLists() {
        when(knowledge.findAllowedSources(1L)).thenReturn(
                new NlpKnowledgeRepository.AllowedSources(List.of(), List.of())
        );

        service.ask(user("1", UserStatus.ACTIVE, UserRoleType.ADMIN), request("질문", conversationId));
        var sent = ArgumentCaptor.forClass(NlpAskRequest.class);
        verify(client).ask(sent.capture());

        assertTrue(sent.getValue().allowedDocIds().isEmpty());
        assertTrue(sent.getValue().allowedQaKeys().isEmpty());
    }

    // 권한 밖의 즉답·후보 근거가 반환되면 사용자에게 전달하지 않는다.
    @ParameterizedTest
    @CsvSource({"QA, false", "DOC, false", "QA, true", "DOC, true"})
    void rejectsUnauthorizedEvidence(String type, boolean candidate) {
        var evidence = evidence(type, "DOC".equals(type) ? "foreign-doc" : null,
                "QA".equals(type) ? "foreign-qa" : null, null);
        when(client.ask(any())).thenReturn(candidate
                ? result("clarify", null, List.of(evidence)) : result("answered", evidence, List.of()));

        assertCode(ErrorCode.NLP_BAD_RESPONSE, request("질문", conversationId));
    }

    // Q&A 자체가 허용되어도 출처 문서가 허용되지 않으면 반환을 거부한다.
    @Test
    void rejectsUnauthorizedSourceDocument() {
        when(client.ask(any())).thenReturn(result("answered", evidence("QA", "foreign-doc", "QA-01", null), List.of()));

        assertCode(ErrorCode.NLP_BAD_RESPONSE, request("질문", conversationId));
    }

    // 유효한 문맥 후보는 순서·출처·현재 문맥 사용 표시를 유지한다.
    @Test
    void preservesContextCandidates() {
        var qa = evidence("QA", "doc-1", "QA-01", null);
        var doc = evidence("DOC", "doc-1", null, null);
        when(client.ask(any())).thenReturn(new NlpAskResponse(
                "clarify", null, List.of(qa, doc), null, 0.3, List.of(), null, "가린 질문", true
        ));

        var response = service.ask(user("1", UserStatus.ACTIVE, UserRoleType.ADMIN), request("질문", conversationId));

        assertTrue(response.contextUsed());
        assertEquals(List.of("QA", "DOC"), response.candidates().stream()
                .map(QuestionResponse.Evidence::type).toList());
        assertEquals("doc-1", response.candidates().getFirst().docId());
    }

    // 외부 주소·프로토콜 상대 주소·역슬래시는 화면 링크로 제공하지 않는다.
    @ParameterizedTest
    @ValueSource(strings = {"https://example.com", "//example.com", "/\\example.com", "relative"})
    void rejectsExternalScreenPaths(String path) {
        when(client.ask(any())).thenReturn(result("answered", evidence("SCREEN", null, null, path), List.of()));

        assertCode(ErrorCode.NLP_BAD_RESPONSE, request("질문", conversationId));
    }

    // 질문 길이는 NLP와 같은 코드 포인트 기준으로 검사한다.
    @Test
    void acceptsFiveHundredUnicodeCodePoints() {
        service.ask(user("1", UserStatus.ACTIVE, UserRoleType.ADMIN), request("😀".repeat(500), conversationId));
        verify(client).ask(any());
    }

    // 공백·누락·500자 초과 질문은 외부 호출 전에 필드 오류로 거부한다.
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "too-long"})
    void rejectsInvalidQuery(String query) {
        String value = "too-long".equals(query) ? "😀".repeat(501) : query;
        var error = assertCode(ErrorCode.VALIDATION_ERROR, request(value, conversationId));
        assertEquals("query", error.getFieldErrors().getFirst().field());
        verifyNoInteractions(businesses, knowledge, client, logs);
    }

    // ID의 형식·범위 오류를 내부 숫자 변환 예외 없이 거부한다.
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"0", "-1", "01", "abc", "999999999999999999999"})
    void rejectsInvalidBusinessIds(String businessId) {
        var error = assertCode(ErrorCode.VALIDATION_ERROR,
                new QuestionRequest(businessId, "질문", conversationId, false, false));
        assertEquals("businessId", error.getFieldErrors().getFirst().field());
        verifyNoInteractions(knowledge, client, logs);
    }

    // 선택 충돌과 기존 대화 ID 없는 알림은 입력 오류로 거부한다.
    @ParameterizedTest
    @CsvSource({"true, true, true, candidateSelected", "true, false, false, conversationId",
            "false, true, false, conversationId"})
    void rejectsInvalidSelections(boolean none, boolean selected, boolean hasId, String field) {
        var error = assertCode(ErrorCode.VALIDATION_ERROR,
                new QuestionRequest("1", "질문", hasId ? conversationId : null, none, selected));
        assertEquals(field, error.getFieldErrors().getFirst().field());
        verifyNoInteractions(businesses, knowledge, client, logs);
    }

    // 비활성 사업은 공통 자료가 있더라도 질문할 수 없다.
    @Test
    void rejectsInactiveBusiness() {
        when(businesses.findById(1L)).thenReturn(Optional.of(new Business("비활성", 0, false)));
        assertCode(ErrorCode.NOT_FOUND, request("질문", conversationId));
        verifyNoInteractions(knowledge, client, logs);
    }

    // 없는 사업은 외부 호출 없이 404로 처리한다.
    @Test
    void rejectsMissingBusiness() {
        when(businesses.findById(1L)).thenReturn(Optional.empty());
        assertCode(ErrorCode.NOT_FOUND, request("질문", conversationId));
        verifyNoInteractions(knowledge, client, logs);
    }

    // 승인 대기·비활성 사용자는 허용 목록을 읽거나 NLP를 호출하지 않는다.
    @ParameterizedTest
    @CsvSource({"PENDING, APPROVAL_REQUIRED", "INACTIVE, ACCOUNT_INACTIVE"})
    void rejectsUnavailableAccounts(UserStatus status, ErrorCode code) {
        var error = assertThrows(BusinessException.class,
                () -> service.ask(user("1", status, UserRoleType.ADMIN), request("질문", conversationId)));
        assertEquals(code, error.getErrorCode());
        verifyNoInteractions(businesses, knowledge, client, logs);
    }

    // 세션 사용자가 없으면 업무 조회 전에 인증 오류를 반환한다.
    @Test
    void rejectsMissingUser() {
        var exception = assertThrows(BusinessException.class,
                () -> service.ask(null, request("질문", conversationId)));
        assertEquals(ErrorCode.UNAUTHENTICATED, exception.getErrorCode());
        verifyNoInteractions(businesses, knowledge, client, logs);
    }

    // 역할이 없는 활성 사용자는 업무 조회 전에 접근을 거부한다.
    @Test
    void rejectsRolelessUser() {
        var roleless = new AuthResponse.UserInfo(
                "1", "test@example.com", "시험", UserStatus.ACTIVE, null, List.of(), List.of()
        );
        var exception = assertThrows(BusinessException.class,
                () -> service.ask(roleless, request("질문", conversationId)));
        assertEquals(ErrorCode.ACCESS_DENIED, exception.getErrorCode());
        verifyNoInteractions(businesses, knowledge, client, logs);
    }

    // 요청 종류를 구분해 질문과 선택 알림이 같은 종류로 저장되지 않게 한다.
    @ParameterizedTest
    @CsvSource({"false, false, QUESTION", "true, false, NONE_SELECTED", "false, true, CANDIDATE_SELECTED"})
    void recordsRequestTypeAfterValidResponse(
            boolean none,
            boolean selected,
            QuestionLogRepository.RequestType type
    ) {
        if (none || selected) {
            when(client.ask(any())).thenReturn(result(none ? "no_answer" : "answered", null, List.of()));
        }
        var response = service.ask(user("1", UserStatus.ACTIVE, UserRoleType.ADMIN),
                new QuestionRequest("1", "질문", conversationId, none, selected));

        verify(logs).record(eq(1L), eq(1L), eq(conversationId), eq(type), any(), eq(response));
    }

    // NLP가 실패하면 질문 원문으로 대체 기록하지 않는다.
    @ParameterizedTest
    @EnumSource(value = ErrorCode.class, names = {"NLP_BAD_RESPONSE", "NLP_UNAVAILABLE", "NLP_TIMEOUT"})
    void doesNotRecordFailedNlpCall(ErrorCode code) {
        when(client.ask(any())).thenThrow(new BusinessException(code));

        assertCode(code, request("질문", conversationId));

        verifyNoInteractions(logs);
    }

    // 기록 실패를 정상 응답으로 숨기거나 NLP 호출을 자동 재시도하지 않는다.
    @Test
    void propagatesLogStorageFailureWithoutRetry() {
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("시험 저장 실패"))
                .when(logs).record(anyLong(), anyLong(), any(), any(), any(), any());

        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                () -> service.ask(user("1", UserStatus.ACTIVE, UserRoleType.ADMIN), request("질문", conversationId)));

        verify(client).ask(any());
    }

    // 공통 오류 코드를 검사하고 필요할 때 필드 오류도 확인할 수 있게 반환한다.
    private BusinessException assertCode(ErrorCode code, QuestionRequest request) {
        var exception = assertThrows(BusinessException.class,
                () -> service.ask(user("1", UserStatus.ACTIVE, UserRoleType.ADMIN), request));
        assertEquals(code, exception.getErrorCode());
        verifyNoInteractions(logs);
        return exception;
    }

    // 활성 역할 사용자 응답을 만든다.
    private AuthResponse.UserInfo user(String id, UserStatus status, UserRoleType role) {
        var org = new AuthResponse.OrgUnitInfo("1", "시험 조직");
        var roleInfo = new AuthResponse.RoleInfo(
                role, role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                role == UserRoleType.LEADER ? LeaderType.ORG_UNIT : null,
                role == UserRoleType.VIEWER ? ViewerTargetRole.ASSIGNEE : null,
                role == UserRoleType.ADMIN ? null : org
        );
        return new AuthResponse.UserInfo(
                id, "test@example.com", "시험", status, org, List.of(), List.of(roleInfo)
        );
    }

    // 일반 질문 요청을 만든다.
    private QuestionRequest request(String query, UUID id) {
        return new QuestionRequest("1", query, id, false, false);
    }

    // 검색 점수와 의도는 내부 DTO에만 포함한다.
    private NlpAskResponse result(
            String status,
            NlpAskResponse.Evidence answer,
            List<NlpAskResponse.Evidence> candidates
    ) {
        var guide = "answered".equals(status) ? new NlpAskResponse.Guide("more", "더 물어보세요") : null;
        return new NlpAskResponse(
                status, answer, candidates, null, 0.8, List.of(), guide, "가린 질문", false
        );
    }

    // 권한 확인에 필요한 QA·문서·화면 근거를 만든다.
    private NlpAskResponse.Evidence evidence(String type, String docId, String qaKey, String path) {
        return new NlpAskResponse.Evidence(type, "근거", "등록 답변", "문서", 1, "출처", docId, path, qaKey, null, 0.8);
    }
}

package com.team1.portal.acceptance.custom.nlp;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.client.NlpAskClient;
import com.team1.portal.domain.nlp.controller.QuestionController;
import com.team1.portal.domain.nlp.dto.NlpAskRequest;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeRepository;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.domain.nlp.service.QuestionLogService;
import com.team1.portal.domain.nlp.service.QuestionService;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CustomQuestionControllerTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final NlpKnowledgeRepository knowledge = mock(NlpKnowledgeRepository.class);
    private final NlpAskClient client = mock(NlpAskClient.class);
    private final QuestionLogService logs = mock(QuestionLogService.class);
    private MockMvc mvc;

    // 실제 Spring 질문 처리와 인증·오류 변환을 연결하고 외부 NLP·기록 저장은 대역으로 둔다.
    @BeforeEach
    void setUp() {
        var session = mock(AuthSession.class);
        var user = new AuthResponse.UserInfo(
                "1", "test@example.com", "시험", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );
        when(session.currentUser(any())).thenReturn(new AuthResponse(user));
        var service = new QuestionService(businesses, knowledge, client, logs);
        mvc = MockMvcBuilders.standaloneSetup(new QuestionController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // T029 주민번호 형식 질문에 대한 NLP 경고를 HTTP 응답에 유지한다. 실제 개인정보 검출은 NLP 시험 범위다.
    // 질문에 주민등록번호 형식 입력 - 개인정보 경고 표시
    @Test
    void T029_relaysPrivacyWarningForResidentNumberQuestion() throws Exception {
        var business = new Business("시험", 0, true);
        ReflectionTestUtils.setField(business, "id", 1L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(knowledge.findAllowedSources(1L)).thenReturn(new NlpKnowledgeRepository.AllowedSources(List.of(), List.of()));
        when(client.ask(any())).thenReturn(new NlpAskResponse(
                "pii_warning", null, List.of(), null, null, List.of(),
                new NlpAskResponse.Guide("rephrase", "개인정보를 빼고 다시 입력해 주세요"), "[개인정보] 확인", false
        ));
        var response = mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("""
                                {"businessId":"1","query":"900101-1234567 확인"}
                                """))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status").value("pii_warning"))
                .andExpect(jsonPath("$.answer").isEmpty())
                .andExpect(jsonPath("$.candidates").isEmpty())
                .andExpect(jsonPath("$.guide.kind").value("rephrase"))
                .andExpect(jsonPath("$.guide.text").value("개인정보를 빼고 다시 입력해 주세요"))
                .andExpect(jsonPath("$.query").doesNotExist()).andReturn();
        assertFalse(response.getResponse().getContentAsString().contains("900101-1234567"));
        var sent = ArgumentCaptor.forClass(NlpAskRequest.class);
        verify(client).ask(sent.capture());
        assertEquals("900101-1234567 확인", sent.getValue().query());
        verify(logs).record(eq(1L), eq(1L), any(), eq(QuestionLogRepository.RequestType.QUESTION),
                argThat(result -> result.status().equals("pii_warning") && result.maskedQuery().equals("[개인정보] 확인")), any());
    }

    // T052: HTTP에서도 코드 포인트 기준 상한을 적용하고 초과 시 query 필드 오류를 반환한다.
    // 500자를 넘는 질문 입력 - 400 VALIDATION_ERROR, field: query
    @ParameterizedTest
    @CsvSource({"가,500,200", "가,501,400", "😀,500,200", "😀,501,400"})
    void T052_rejectsOversizedQueryWithFieldError(
            String character, // 반복할 코드 포인트 한 개
            int length, // 입력할 코드 포인트 수
            int expected // 기대 HTTP 상태 코드
    ) throws Exception {
        String query = character.repeat(length);
        if (expected == 200) {
            var business = new Business("시험", 0, true);
            ReflectionTestUtils.setField(business, "id", 1L);
            when(businesses.findById(1L)).thenReturn(Optional.of(business));
            when(knowledge.findAllowedSources(1L))
                    .thenReturn(new NlpKnowledgeRepository.AllowedSources(List.of(), List.of()));
            when(client.ask(any())).thenReturn(new NlpAskResponse(
                    "no_answer", null, List.of(), null, null, List.of(), null, "가린 질문", false
            ));
        }
        var response = mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("{\"businessId\":\"1\",\"query\":\"" + query + "\"}"))
                .andExpect(status().is(expected));
        if (expected == 400) {
            response.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("query"));
            verifyNoInteractions(businesses, knowledge, client, logs);
        } else {
            response.andExpect(jsonPath("$.status").value("no_answer"));
            verify(client).ask(argThat(request -> query.equals(request.query())));
            verify(logs).record(eq(1L), eq(1L), any(), eq(QuestionLogRepository.RequestType.QUESTION), any(), any());
        }
    }

    // 후보 선택 알림에서 직전 질문과 대화 ID를 유지하고 현재 접근 범위를 다시 조회한다.
    // 되묻기 후보 선택 - 같은 질문·대화 ID로 선택 알림 전송, 문서·Q&A 접근 범위 재계산
    @Test
    void T053_preservesCandidateSelectionNotification() throws Exception {
        var id = UUID.fromString("66e8a852-59e5-4681-b681-36c43d267ee8");
        var business = new Business("시험", 0, true);
        ReflectionTestUtils.setField(business, "id", 1L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(knowledge.findAllowedSources(1L)).thenReturn(
                new NlpKnowledgeRepository.AllowedSources(List.of("doc-1"), List.of("QA-01")),
                new NlpKnowledgeRepository.AllowedSources(List.of("doc-2"), List.of("QA-02"))
        );
        var candidate = new NlpAskResponse.Evidence(
                "SCREEN", "내 할 일", null, null, null, null, null, "/my-tasks", null, "tasks", 0.6
        );
        when(client.ask(any())).thenReturn(
                new NlpAskResponse(
                        "clarify", null, List.of(candidate), null, null, List.of(), null, "질문", false
                ),
                new NlpAskResponse(
                        "answered", null, List.of(), null, null, List.of(),
                        new NlpAskResponse.Guide("more", "더 물어보세요"), "질문", false
                )
        );
        mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("""
                                {"businessId":"1","query":"질문","conversationId":"%s"}
                                """.formatted(id)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("clarify"))
                .andExpect(jsonPath("$.candidates[0].path").value("/my-tasks"));
        mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("""
                                {"businessId":"1","query":"질문","conversationId":"%s","candidateSelected":true}
                                """.formatted(id)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("answered"))
                .andExpect(jsonPath("$.answer").isEmpty())
                .andExpect(jsonPath("$.guide.kind").value("more"));

        var sent = ArgumentCaptor.forClass(NlpAskRequest.class);
        verify(client, times(2)).ask(sent.capture());
        var first = sent.getAllValues().getFirst();
        var selected = sent.getValue();
        assertEquals(List.of("doc-1"), first.allowedDocIds());
        assertEquals(List.of("doc-2"), selected.allowedDocIds());
        assertEquals(List.of("QA-02"), selected.allowedQaKeys());
        assertEquals(first.query(), selected.query());
        assertEquals(first.conversationId(), selected.conversationId());
        assertTrue(selected.candidateSelected());
        assertFalse(selected.noneSelected());
        verify(knowledge, times(2)).findAllowedSources(1L);
        verify(logs).record(eq(1L), eq(1L), eq(id), eq(QuestionLogRepository.RequestType.CANDIDATE_SELECTED),
                any(), argThat(response -> response.answer() == null && "more".equals(response.guide().kind())));
    }

    // 해당 없음 선택 알림을 NLP에 전달하고 답 없음과 재질문 안내를 응답한다.
    // 되묻기에서 ‘해당 없음’ 선택 - NLP에 선택 알림 전송, 답 없음·재질문 안내 반환
    @Test
    void T054_bindsConversationAndNoneSelection() throws Exception {
        var business = new Business("시험", 0, true);
        ReflectionTestUtils.setField(business, "id", 1L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(knowledge.findAllowedSources(1L))
                .thenReturn(new NlpKnowledgeRepository.AllowedSources(List.of(), List.of()));
        when(client.ask(any())).thenReturn(new NlpAskResponse(
                "no_answer", null, List.of(), null, null, List.of(),
                new NlpAskResponse.Guide("rephrase", "다시 말씀해 주세요"), "가린 질문", false
        ));
        var id = UUID.fromString("66e8a852-59e5-4681-b681-36c43d267ee8");
        mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("""
                                {"businessId":"1","query":"현재 질문","conversationId":"%s","noneSelected":true}
                                """.formatted(id)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(id.toString()))
                .andExpect(jsonPath("$.status").value("no_answer"))
                .andExpect(jsonPath("$.guide.kind").value("rephrase"))
                .andExpect(jsonPath("$.guide.text").value("다시 말씀해 주세요"));
        var sent = ArgumentCaptor.forClass(NlpAskRequest.class);
        verify(client).ask(sent.capture());
        assertTrue(sent.getValue().noneSelected());
        assertFalse(sent.getValue().candidateSelected());
        assertEquals("u1:b1:" + id, sent.getValue().conversationId());
        verify(logs).record(eq(1L), eq(1L), eq(id),
                eq(QuestionLogRepository.RequestType.NONE_SELECTED), any(), any());
    }
}

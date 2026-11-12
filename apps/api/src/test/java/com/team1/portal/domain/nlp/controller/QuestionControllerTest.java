package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.client.NlpAskClient;
import com.team1.portal.domain.nlp.dto.NlpAskRequest;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeRepository;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.domain.nlp.service.QuestionService;
import com.team1.portal.domain.nlp.service.QuestionLogService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class QuestionControllerTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final NlpKnowledgeRepository knowledge = mock(NlpKnowledgeRepository.class);
    private final NlpAskClient client = mock(NlpAskClient.class);
    private final QuestionLogService logs = mock(QuestionLogService.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 질문 서비스·인증 인터셉터·오류 처리기로 HTTP 입력부터 결과 변환까지 연결한다.
    @BeforeEach
    void setUp() {
        var user = new AuthResponse.UserInfo("1", "test@example.com", "시험", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(
                        UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null
                )));
        when(session.currentUser(any())).thenReturn(new AuthResponse(user));
        var business = new Business("시험", 0, true);
        ReflectionTestUtils.setField(business, "id", 1L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(knowledge.findAllowedSources(1L)).thenReturn(
                new NlpKnowledgeRepository.AllowedSources(List.of("doc-1"), List.of("QA-01"))
        );
        var answer = new NlpAskResponse.Evidence(
                "QA", "안내", "등록 답변", "문서명", 2, "출처", "doc-1", null, "QA-01", "intent-1", 0.8
        );
        when(client.ask(any())).thenReturn(new NlpAskResponse(
                "answered", answer, List.of(), "intent-1", 0.8, List.of(),
                new NlpAskResponse.Guide("more", "더 물어보세요"), "가린 질문", false
        ));
        var service = new QuestionService(businesses, knowledge, client, logs);
        mvc = MockMvcBuilders.standaloneSetup(new QuestionController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 화면용 출처는 camelCase로 반환하고 원문·내부 문맥 ID·평가 점수는 노출하지 않는다.
    @Test
    void returnsPublicQuestionResultWithoutInternalMetadata() throws Exception {
        var http = mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"businessId\":\"1\",\"query\":\"현재 질문\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.conversationId").isString())
                .andExpect(jsonPath("$.status").value("answered"))
                .andExpect(jsonPath("$.answer.docTitle").value("문서명"))
                .andExpect(jsonPath("$.answer.docId").value("doc-1"))
                .andExpect(jsonPath("$.answer.qaKey").value("QA-01"))
                .andExpect(jsonPath("$.answer.page").value(2))
                .andExpect(jsonPath("$.guide.kind").value("more"))
                .andExpect(jsonPath("$.contextUsed").value(false))
                .andExpect(jsonPath("$.confidence").doesNotExist())
                .andExpect(jsonPath("$.intents").doesNotExist())
                .andExpect(jsonPath("$.answer.score").doesNotExist())
                .andExpect(jsonPath("$.answer.intent").doesNotExist())
                .andExpect(jsonPath("$.query").doesNotExist())
                .andExpect(jsonPath("$.masked_query").doesNotExist()).andReturn();
        var sent = ArgumentCaptor.forClass(NlpAskRequest.class);
        verify(client).ask(sent.capture());
        assertEquals("현재 질문", sent.getValue().query());
        assertEquals(List.of("doc-1"), sent.getValue().allowedDocIds());
        var body = new tools.jackson.databind.ObjectMapper().readTree(http.getResponse().getContentAsString());
        var id = java.util.UUID.fromString(body.get("conversationId").asString());
        assertEquals("u1:b1:" + id, sent.getValue().conversationId());
    }

    // 대화 UUID와 해당 없음 알림을 바인딩하고 NLP 안내를 그대로 반환한다.
    @Test
    void bindsConversationAndNoneSelection() throws Exception {
        when(client.ask(any())).thenReturn(new NlpAskResponse(
                "no_answer", null, List.of(), null, null, List.of(),
                new NlpAskResponse.Guide("rephrase", "다시 말씀해 주세요"), "가린 질문", false
        ));
        String id = "66e8a852-59e5-4681-b681-36c43d267ee8";
        mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("""
                                {"businessId":"1","query":"현재 질문","conversationId":"%s","noneSelected":true}
                                """.formatted(id)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(id))
                .andExpect(jsonPath("$.status").value("no_answer"))
                .andExpect(jsonPath("$.guide.kind").value("rephrase"));
        var sent = ArgumentCaptor.forClass(NlpAskRequest.class);
        verify(client).ask(sent.capture());
        assertTrue(sent.getValue().noneSelected());
        assertFalse(sent.getValue().candidateSelected());
        assertEquals("u1:b1:" + id, sent.getValue().conversationId());
        verify(logs).record(eq(1L), eq(1L), eq(java.util.UUID.fromString(id)),
                eq(QuestionLogRepository.RequestType.NONE_SELECTED), any(), any());
    }

    // 누락·형식 오류와 비정상 UUID는 외부 호출 전에 400으로 반환한다.
    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"businessId\":\"1\",\"query\":\" \"}",
            "{\"businessId\":\"abc\",\"query\":\"질문\"}",
            "{\"businessId\":\"1\",\"query\":\"질문\",\"conversationId\":\"bad-id\"}",
            "{\"businessId\":\"1\",\"query\":\"질문\",\"noneSelected\":true}",
            "{\"businessId\":\"1\",\"query\":\"질문\",\"noneSelected\":true,\"candidateSelected\":true}"
    })
    void rejectsInvalidHttpInput(String json) throws Exception {
        mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(json))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(client, logs);
    }

    // 500자 초과 입력은 query 필드 오류로 반환한다.
    @Test
    void rejectsOversizedQueryWithFieldError() throws Exception {
        mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("{\"businessId\":\"1\",\"query\":\"" + "가".repeat(501) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("query"));
        verifyNoInteractions(client, logs);
    }
}

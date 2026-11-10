package com.team1.portal.domain.nlp.client;

import com.team1.portal.domain.nlp.dto.NlpAskRequest;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.global.config.NlpClientConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class NlpAskClientTest {
    private MockRestServiceServer server;
    private NlpAskClient client;

    // 운영 설정과 같은 클라이언트에 가짜 NLP 응답만 연결한다.
    @BeforeEach
    void setUp() {
        RestClient.Builder builder = new NlpClientConfig().nlpRestClient(
                URI.create("http://localhost:8000"), "test-token",
                Duration.ofSeconds(3), Duration.ofSeconds(10)
        ).mutate();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new NlpAskClient(builder.build());
    }

    // 허용 목록·대화·선택 필드를 NLP의 snake_case 이름으로 전달한다.
    @Test
    void sendsRequestUsingNlpFieldNames() {
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Service-Token", "test-token"))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                        {"query":"질문", "allowed_doc_ids":["doc-1"], "allowed_qa_keys":["QA-01"],
                         "conversation_id":"chat-1", "none_selected":false, "candidate_selected":true}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("""
                        {"status":"answered", "answer":null, "candidates":[], "intent":null,
                         "confidence":null, "intents":[], "guide":{"kind":"more","text":"더 물어보세요"},
                         "masked_query":"질문", "context_used":false}
                        """, MediaType.APPLICATION_JSON));

        NlpAskResponse response = client.ask(new NlpAskRequest(
                "질문", List.of("doc-1"), List.of("QA-01"), "chat-1", false, true
        ));

        assertEquals("answered", response.status());
        assertNull(response.answer());
        assertNull(response.confidence());
        assertEquals("more", response.guide().kind());
        server.verify();
    }

    // 일반 즉답의 답변과 출처를 선택 알림의 빈 답변과 구분해 읽는다.
    @Test
    void readsAnsweredEvidence() {
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withSuccess("""
                        {"status":"answered", "answer":{
                          "type":"QA","label":"안내","text":"등록 답변","doc_title":"안내서",
                          "page":1,"quote":"출처 인용","doc_id":"doc-1","qa_key":"QA-01",
                          "intent":"leave","score":0.8},
                         "candidates":[],"intent":"leave","confidence":0.8,"intents":[],
                         "guide":{"kind":"more","text":"더 물어보세요"},
                         "masked_query":"질문","context_used":false}
                        """, MediaType.APPLICATION_JSON));

        NlpAskResponse response = client.ask(request());

        assertEquals("answered", response.status());
        assertEquals("등록 답변", response.answer().text());
        assertEquals("안내서", response.answer().docTitle());
        assertEquals(1, response.answer().page());
        assertEquals("출처 인용", response.answer().quote());
        assertEquals("leave", response.intent());
        server.verify();
    }

    // 문맥 후보·마스킹 질문·근거 출처를 변형하거나 즉답으로 바꾸지 않는다.
    @Test
    void readsContextCandidatesAndEvidence() {
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withSuccess("""
                        {"status":"clarify", "answer":null,
                         "candidates":[
                           {"type":"QA","label":"안내","text":"답변","doc_title":"문서", "page":2,
                            "quote":"인용","doc_id":"doc-1","path":null,"qa_key":"QA-01",
                            "intent":"leave","score":0.72},
                           {"type":"DOC","label":"구절","quote":"본문","doc_id":"doc-2"},
                           {"type":"SCREEN","label":"화면","path":"/my-tasks"}],
                         "intent":null,"confidence":0.3,
                         "intents":[{"intent":"leave","name":"휴가","confidence":0.6}],
                         "guide":null,"masked_query":"[개인정보] 질문","context_used":true}
                        """, MediaType.APPLICATION_JSON));

        NlpAskResponse response = client.ask(request());

        assertEquals("clarify", response.status());
        assertTrue(response.contextUsed());
        assertEquals(0.3, response.confidence());
        assertEquals("[개인정보] 질문", response.maskedQuery());
        assertEquals(List.of("QA", "DOC", "SCREEN"),
                response.candidates().stream().map(NlpAskResponse.Evidence::type).toList());
        assertEquals("문서", response.candidates().getFirst().docTitle());
        assertEquals("QA-01", response.candidates().getFirst().qaKey());
        assertEquals("doc-1", response.candidates().getFirst().docId());
        assertEquals("/my-tasks", response.candidates().get(2).path());
        assertEquals("leave", response.intents().getFirst().intent());
        server.verify();
    }

    // 답 없음과 개인정보 경고를 같은 상태로 합치지 않는다.
    @Test
    void preservesNoAnswerAndPiiWarning() {
        for (String status : List.of("no_answer", "pii_warning")) {
            server.expect(requestTo("http://localhost:8000/v1/ask"))
                    .andRespond(withSuccess("""
                            {"status":"%s","answer":null,"candidates":[],"intents":[],
                             "guide":{"kind":"contact","text":"안내"},
                             "masked_query":"가린 질문","context_used":false}
                            """.formatted(status), MediaType.APPLICATION_JSON));
        }
        assertEquals("no_answer", client.ask(request()).status());
        assertEquals("pii_warning", client.ask(request()).status());
        server.verify();
    }

    // NLP 오류는 답 없음으로 위장하지 않으며 추가 요청 없이 호출자에게 전달한다.
    @Test
    void propagatesServerFailureWithoutRetry() {
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThrows(HttpServerErrorException.ServiceUnavailable.class, () -> client.ask(request()));

        server.verify();
    }

    // 응답 본문 누락을 정상 답변으로 반환하지 않는다.
    @Test
    void rejectsMissingResponseBody() {
        server.expect(requestTo("http://localhost:8000/v1/ask")).andRespond(withNoContent());

        assertThrows(IllegalStateException.class, () -> client.ask(request()));

        server.verify();
    }

    // 허용 목록 누락은 허용 없음으로 처리하고 서로 배타적인 선택 알림은 거부한다.
    @Test
    void normalizesAllowListsAndRejectsConflictingSelections() {
        assertTrue(request().allowedDocIds().isEmpty());
        assertTrue(request().allowedQaKeys().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new NlpAskRequest(
                "질문", List.of(), List.of(), "chat-1", true, true
        ));
    }

    // 검색 권한과 문맥이 없는 최소 내부 요청을 만든다.
    private NlpAskRequest request() {
        return new NlpAskRequest("질문", null, null, null, false, false);
    }
}

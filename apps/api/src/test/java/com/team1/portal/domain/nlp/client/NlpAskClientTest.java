package com.team1.portal.domain.nlp.client;

import com.team1.portal.domain.nlp.dto.NlpAskRequest;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.global.config.NlpClientConfig;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.json.JsonCompareMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.io.IOException;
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

        assertFailure(ErrorCode.NLP_UNAVAILABLE);

        server.verify();
    }

    // 응답 본문 누락을 정상 답변으로 반환하지 않는다.
    @Test
    void rejectsMissingResponseBody() {
        server.expect(requestTo("http://localhost:8000/v1/ask")).andRespond(withNoContent());

        assertFailure(ErrorCode.NLP_BAD_RESPONSE);

        server.verify();
    }

    // 외부 인증 오류를 사용자 로그인 만료로 전달하지 않고 상태별 서비스 오류로 바꾼다.
    @ParameterizedTest
    @CsvSource({
            "302, NLP_BAD_RESPONSE", "400, NLP_BAD_RESPONSE", "401, NLP_BAD_RESPONSE",
            "403, NLP_BAD_RESPONSE", "429, NLP_UNAVAILABLE", "500, NLP_BAD_RESPONSE",
            "502, NLP_BAD_RESPONSE", "504, NLP_TIMEOUT"
    })
    void mapsUpstreamHttpErrorsWithoutExposingBody(int status, ErrorCode code) {
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withStatus(HttpStatus.valueOf(status))
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"query\":\"원문 개인정보\",\"token\":\"secret-token\"}"));

        assertFailure(code);

        server.verify();
    }

    // 연결 거절과 일반 입출력 오류를 시간 초과로 오인하지 않는다.
    @Test
    void mapsConnectionFailureToUnavailable() {
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withException(new ConnectException("private-host")));
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withException(new IOException("private-transport-detail")));

        assertFailure(ErrorCode.NLP_UNAVAILABLE);
        assertFailure(ErrorCode.NLP_UNAVAILABLE);

        server.verify();
    }

    // JDK·소켓 시간 초과와 중첩된 원인을 같은 제한 시간 초과로 변환한다.
    @Test
    void mapsTimeoutCausesToGatewayTimeout() {
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withException(new HttpTimeoutException("private-query")));
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withException(new SocketTimeoutException("private-token")));
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withException(new IOException("transport", new HttpTimeoutException("timeout"))));

        assertFailure(ErrorCode.NLP_TIMEOUT);
        assertFailure(ErrorCode.NLP_TIMEOUT);
        assertFailure(ErrorCode.NLP_TIMEOUT);

        server.verify();
    }

    // 깨진 JSON·지원하지 않는 응답 형식은 내부 파싱 예외 없이 처리한다.
    @Test
    void rejectsUnreadableResponses() {
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withSuccess("{private-query", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withSuccess("private-query", MediaType.TEXT_HTML));

        assertFailure(ErrorCode.NLP_BAD_RESPONSE);
        assertFailure(ErrorCode.NLP_BAD_RESPONSE);

        server.verify();
    }

    // 빈·알 수 없는 상태, 저장용 질문 누락과 상태에 모순된 답변을 차단한다.
    @ParameterizedTest
    @ValueSource(strings = {
            "{\"status\":null}",
            "{\"status\":\"unknown\"}",
            "{\"status\":\"no_answer\",\"masked_query\":null}",
            "{\"status\":\"no_answer\",\"masked_query\":\" \"}",
            "{\"status\":\"no_answer\",\"candidates\":null}",
            "{\"status\":\"no_answer\",\"intents\":null}",
            "{\"status\":\"answered\",\"answer\":null}",
            "{\"status\":\"no_answer\",\"answer\":{\"type\":\"QA\"}}",
            "{\"status\":\"no_answer\",\"context_used\":true}",
            "{\"status\":\"clarify\",\"candidates\":[]}",
            "{\"status\":\"clarify\",\"candidates\":[null]}",
            "{\"status\":\"no_answer\",\"candidates\":[{\"type\":\"QA\"}]}"
    })
    void rejectsIncompleteOrInconsistentResponse(String overrideJson) {
        var mapper = new tools.jackson.databind.ObjectMapper();
        var body = mapper.createObjectNode()
                .put("status", "no_answer")
                .put("masked_query", "질문");
        body.putArray("candidates");
        body.putArray("intents");
        body.setAll((tools.jackson.databind.node.ObjectNode) mapper.readTree(overrideJson));
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andRespond(withSuccess(mapper.writeValueAsString(body), MediaType.APPLICATION_JSON));

        assertFailure(ErrorCode.NLP_BAD_RESPONSE);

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

    // 외부 본문·내부 원인 대신 고정된 공통 오류만 남기는지 확인한다.
    private void assertFailure(ErrorCode expected) {
        BusinessException exception = assertThrows(BusinessException.class, () -> client.ask(request()));
        assertEquals(expected, exception.getErrorCode());
        assertEquals(expected.getMessage(), exception.getMessage());
        assertTrue(exception.getFieldErrors().isEmpty());
        assertNull(exception.getCause());
    }

    // 검색 권한과 문맥이 없는 최소 내부 요청을 만든다.
    private NlpAskRequest request() {
        return new NlpAskRequest("질문", null, null, null, false, false);
    }
}

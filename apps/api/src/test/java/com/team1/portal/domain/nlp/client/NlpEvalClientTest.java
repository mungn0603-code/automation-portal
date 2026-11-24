package com.team1.portal.domain.nlp.client;

import com.team1.portal.domain.nlp.dto.NlpEvalRequest;
import com.team1.portal.global.config.NlpClientConfig;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class NlpEvalClientTest {
    private MockRestServiceServer server;
    private NlpEvalClient client;

    // 문서용 NLP 클라이언트 설정에 가짜 NLP 응답만 연결한다.
    @BeforeEach
    void setUp() {
        RestClient.Builder builder = new NlpClientConfig().nlpDocumentRestClient(
                URI.create("http://localhost:8000"), "test-token", Duration.ofSeconds(3), Duration.ofSeconds(60)
        ).mutate();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new NlpEvalClient(builder.build());
    }

    // CSV를 그대로 넘기고 snake_case 응답을 원점수 그대로 읽는다.
    @Test
    void sendsCsvAndReadsRawScores() {
        server.expect(requestTo("http://localhost:8000/v1/eval"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Service-Token", "test-token"))
                .andExpect(content().json("{\"csv\":\"question,intent\\n연차,annual_leave\\n\"}", JsonCompareMode.STRICT))
                .andRespond(withSuccess("""
                        {"answer_threshold":0.76, "clarify_threshold":0.52, "scored":1, "hits":1,
                         "unknown_intents":[], "rows":[{"masked_query":"연차", "expected":"annual_leave",
                         "top3":["annual_leave"], "hit":true, "status":"answered", "top_score":0.7612345678}]}
                        """, MediaType.APPLICATION_JSON));

        var response = client.evaluate(new NlpEvalRequest("question,intent\n연차,annual_leave\n"));

        assertEquals(0.76, response.answerThreshold());
        assertEquals(1, response.hits());
        assertEquals(0.7612345678, response.rows().getFirst().topScore());
        assertEquals("연차", response.rows().getFirst().maskedQuery());
        server.verify();
    }

    // NLP 입력 오류는 csv 필드 오류로, 나머지는 NLP 오류 코드로 바꾸고 외부 본문은 전달하지 않는다.
    @ParameterizedTest
    @CsvSource({"BAD_REQUEST,VALIDATION_ERROR", "UNPROCESSABLE_CONTENT,VALIDATION_ERROR",
            "SERVICE_UNAVAILABLE,NLP_UNAVAILABLE", "GATEWAY_TIMEOUT,NLP_TIMEOUT", "UNAUTHORIZED,NLP_BAD_RESPONSE"})
    void mapsNlpErrors(HttpStatus status, ErrorCode code) {
        server.expect(requestTo("http://localhost:8000/v1/eval")).andRespond(withStatus(status).body("secret"));

        var exception = assertThrows(BusinessException.class,
                () -> client.evaluate(new NlpEvalRequest("question,intent\n")));

        assertEquals(code, exception.getErrorCode());
    }

    // 문항 목록이 빠진 응답은 정상 결과로 쓰지 않는다.
    @Test
    void rejectsIncompleteResponse() {
        server.expect(requestTo("http://localhost:8000/v1/eval")).andRespond(withSuccess("""
                {"answer_threshold":0.76, "clarify_threshold":0.52, "scored":0, "hits":0, "unknown_intents":[]}
                """, MediaType.APPLICATION_JSON));

        var exception = assertThrows(BusinessException.class,
                () -> client.evaluate(new NlpEvalRequest("question,intent\n")));

        assertEquals(ErrorCode.NLP_BAD_RESPONSE, exception.getErrorCode());
    }
}

package com.team1.portal.domain.nlp.client;

import com.team1.portal.domain.nlp.dto.NlpKnowledgeRequest;
import com.team1.portal.global.config.NlpClientConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.ConnectException;
import java.net.URI;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class NlpKnowledgeClientTest {
    private MockRestServiceServer server;
    private NlpKnowledgeClient client;

    // 운영과 동일한 지식 전용 설정에 가짜 HTTP 서버를 연결한다.
    @BeforeEach
    void setUp() {
        RestClient.Builder builder = new NlpClientConfig().nlpKnowledgeRestClient(
                URI.create("http://localhost:8000"), "test-token",
                Duration.ofSeconds(3), Duration.ofSeconds(30)
        ).mutate();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new NlpKnowledgeClient(builder.build());
    }

    // 전체 교체 계약의 필드·인증을 확인하고 동일 판을 명시적으로 재전송할 수 있다.
    @Test
    void replacesKnowledgeAndAllowsSameRevisionReplay() {
        for (int i = 0; i < 2; i++) {
            server.expect(requestTo("http://localhost:8000/v1/kb"))
                    .andExpect(method(HttpMethod.PUT))
                    .andExpect(header("X-Service-Token", "test-token"))
                    .andExpect(content().json("""
                            {"revision":12,"intents":[{"intent_key":"leave","name":"휴가",
                            "business":"사업 1;사업 2","target_type":"QA","target":"QA-01"}],
                            "examples":[{"intent_key":"leave","example":"휴가 신청"}],
                            "qa":[{"qa_key":"QA-01","business":"","question":"휴가?",
                            "answer":"신청 안내","source_doc":"안내서","source_page":null}]}
                            """, JsonCompareMode.STRICT))
                    .andRespond(withSuccess("""
                            {"revision":12,"intents":1,"qa":1,"config_fingerprint":"abc"}
                            """, MediaType.APPLICATION_JSON));
        }
        assertEquals(12L, client.replace(request()).revision());
        assertEquals(12L, client.replace(request()).revision());
        server.verify();
    }

    // 데이터·인증·판 충돌과 일시 장애를 분리하며 외부 오류 본문은 예외에 남기지 않는다.
    @ParameterizedTest
    @CsvSource({"400,INVALID_KNOWLEDGE", "422,INVALID_KNOWLEDGE", "401,UNAUTHORIZED",
            "403,UNAUTHORIZED", "409,STALE_REVISION", "429,RETRYABLE", "500,RETRYABLE",
            "502,RETRYABLE", "503,RETRYABLE", "504,RETRYABLE", "302,BAD_RESPONSE"})
    void classifiesFailureWithoutAutomaticReplay(int status, NlpKnowledgeClient.FailureKind kind) {
        server.expect(requestTo("http://localhost:8000/v1/kb"))
                .andRespond(withStatus(HttpStatusCode.valueOf(status)).body("sensitive-external-body"));
        var failure = assertThrows(NlpKnowledgeClient.Failure.class, () -> client.replace(request()));
        assertEquals(kind, failure.kind());
        assertFalse(failure.getMessage().contains("sensitive"));
        assertNull(failure.getCause());
        server.verify();
    }

    // 연결 실패와 응답 시간 초과 모두 같은 판 재전송이 가능한 장애로 분류한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void classifiesTransportFailure(boolean timeout) {
        server.expect(requestTo("http://localhost:8000/v1/kb"))
                .andRespond(withException(timeout ? new SocketTimeoutException("secret")
                        : new ConnectException("secret")));
        var failure = assertThrows(NlpKnowledgeClient.Failure.class, () -> client.replace(request()));
        assertEquals(NlpKnowledgeClient.FailureKind.RETRYABLE, failure.kind());
        assertNull(failure.getCause());
        server.verify();
    }

    // HTTP 성공이어도 판·개수·식별값이 맞지 않거나 JSON이 깨지면 성공으로 쓰지 않는다.
    @ParameterizedTest
    @ValueSource(strings = {"null", "{}", "invalid-json",
            "{\"revision\":11,\"intents\":1,\"qa\":1,\"config_fingerprint\":\"abc\"}",
            "{\"revision\":12,\"intents\":2,\"qa\":1,\"config_fingerprint\":\"abc\"}",
            "{\"revision\":12,\"intents\":1,\"qa\":0,\"config_fingerprint\":\"abc\"}",
            "{\"revision\":12,\"intents\":1,\"qa\":1,\"config_fingerprint\":\"\"}"})
    void rejectsInvalidReplacement(String body) {
        server.expect(requestTo("http://localhost:8000/v1/kb"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        var failure = assertThrows(NlpKnowledgeClient.Failure.class, () -> client.replace(request()));
        assertEquals(NlpKnowledgeClient.FailureKind.BAD_RESPONSE, failure.kind());
        server.verify();
    }

    // 시드 시작의 null과 DB 비교에 필요한 낮거나 같거나 높은 판을 그대로 보존한다.
    @ParameterizedTest
    @ValueSource(strings = {"null", "1", "12", "13"})
    void readsHealthRevision(String revision) {
        server.expect(requestTo("http://localhost:8000/health"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"status\":\"ok\",\"kb_revision\":" + revision
                        + ",\"config_fingerprint\":\"abc\"}", MediaType.APPLICATION_JSON));
        assertEquals("null".equals(revision) ? null : Long.valueOf(revision), client.health().kbRevision());
        server.verify();
    }

    // 비정상 상태·음수 판·잘못된 응답은 복구 판단에 사용하지 않는다.
    @ParameterizedTest
    @ValueSource(strings = {"{}", "invalid-json", "null",
            "{\"status\":\"down\",\"kb_revision\":12,\"config_fingerprint\":\"abc\"}",
            "{\"status\":\"ok\",\"kb_revision\":0,\"config_fingerprint\":\"abc\"}"})
    void rejectsInvalidHealth(String body) {
        server.expect(requestTo("http://localhost:8000/health"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        var failure = assertThrows(NlpKnowledgeClient.Failure.class, client::health);
        assertEquals(NlpKnowledgeClient.FailureKind.BAD_RESPONSE, failure.kind());
        server.verify();
    }

    // 전송 계약을 검증할 대표 Q&A 지식을 구성한다.
    private NlpKnowledgeRequest request() {
        return new NlpKnowledgeRequest(12,
                List.of(new NlpKnowledgeRequest.Intent("leave", "휴가", "사업 1;사업 2", "QA", "QA-01")),
                List.of(new NlpKnowledgeRequest.Example("leave", "휴가 신청")),
                List.of(new NlpKnowledgeRequest.Qa("QA-01", "", "휴가?", "신청 안내", "안내서", null))
        );
    }
}

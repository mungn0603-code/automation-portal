package com.team1.portal.domain.document.client;

import com.team1.portal.global.config.NlpClientConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Duration;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class DocumentIndexClientTest {
    private MockRestServiceServer server;
    private DocumentIndexClient client;

    // 실제 인증·시간 제한 설정에 가짜 NLP 응답을 연결한다.
    @BeforeEach
    void setUp() {
        var builder = new NlpClientConfig().nlpDocumentRestClient(URI.create("http://localhost:8000"), "test-token",
                Duration.ofSeconds(3), Duration.ofSeconds(60)).mutate();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new DocumentIndexClient(builder.build(), new ObjectMapper());
    }

    // 문서 ID·제목·PDF 원본과 인증 토큰을 계약의 multipart 이름으로 전달한다.
    @Test
    void indexesPdfUsingDatabaseDocumentId() {
        server.expect(requestTo("http://localhost:8000/v1/index"))
                .andExpect(method(HttpMethod.POST)).andExpect(header("X-Service-Token", "test-token"))
                .andExpect(content().string(containsString("name=\"doc_id\"")))
                .andExpect(content().string(containsString("name=\"title\"")))
                .andExpect(content().string(containsString("%PDF-")))
                .andExpect(content().string(containsString("\r\n\r\n7\r\n")))
                .andRespond(withSuccess("{\"doc_id\":\"7\",\"pages\":1,\"chunks\":2}", MediaType.APPLICATION_JSON));
        assertDoesNotThrow(() -> client.index(7, "안내서", "manual.pdf", pdf()));
        server.verify();
    }

    // 텍스트 없음과 잘못된 PDF를 구분하고 오류 본문은 예외에 보관하지 않는다.
    @ParameterizedTest
    @ValueSource(strings = {"NO_TEXT", "INVALID_FILE"})
    void distinguishesPdfFailures(String code) {
        server.expect(requestTo("http://localhost:8000/v1/index"))
                .andRespond(withStatus(HttpStatusCode.valueOf(422)).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"" + code + "\",\"message\":\"sensitive-body\"}"));
        var error = assertThrows(DocumentIndexClient.Failure.class,
                () -> client.index(7, "title", "manual.pdf", pdf()));
        assertEquals(code, error.kind().name());
        assertNull(error.getCause());
        assertEquals(code, error.getMessage());
    }

    // 인증·일시 장애·지원하지 않는 응답을 구분하며 자동 재전송하지 않는다.
    @ParameterizedTest
    @CsvSource({"401,UNAUTHORIZED", "500,RETRYABLE", "503,RETRYABLE", "400,BAD_RESPONSE"})
    void classifiesHttpFailures(int status, String kind) {
        server.expect(requestTo("http://localhost:8000/v1/index"))
                .andRespond(withStatus(HttpStatusCode.valueOf(status)).body("sensitive-body"));
        var error = assertThrows(DocumentIndexClient.Failure.class,
                () -> client.index(7, "title", "manual.pdf", pdf()));
        assertEquals(kind, error.kind().name());
        server.verify();
    }

    // 삭제 재전송의 404는 HTML 오류 본문이 있어도 이미 삭제된 결과로 처리한다.
    @ParameterizedTest
    @ValueSource(ints = {200, 404})
    void deletesIdempotently(int status) {
        server.expect(requestTo("http://localhost:8000/v1/index/7"))
                .andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatusCode.valueOf(status)).contentType(MediaType.APPLICATION_JSON)
                        .body(status == 200 ? "{\"doc_id\":\"7\",\"deleted\":true}" : "not-json"));
        assertDoesNotThrow(() -> client.delete(7));
        server.verify();
    }

    // 잘못된 성공 ID·빈 구절·깨진 JSON은 정상 색인으로 쓰지 않는다.
    @ParameterizedTest
    @ValueSource(strings = {"{}", "invalid-json", "{\"doc_id\":\"8\",\"pages\":1,\"chunks\":2}",
            "{\"doc_id\":\"7\",\"pages\":1,\"chunks\":0}"})
    void rejectsMalformedSuccess(String body) {
        server.expect(requestTo("http://localhost:8000/v1/index"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertEquals(DocumentIndexClient.Kind.BAD_RESPONSE,
                assertThrows(DocumentIndexClient.Failure.class,
                        () -> client.index(7, "title", "manual.pdf", pdf())).kind());
    }

    // 삭제 완료 응답이 불완전하면 원본 파일 정리 단계로 진행하지 않는다.
    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"doc_id\":\"7\",\"deleted\":false}",
            "{\"doc_id\":\"8\",\"deleted\":true}"})
    void rejectsIncompleteDeletionAcknowledgement(String body) {
        server.expect(requestTo("http://localhost:8000/v1/index/7"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertEquals(DocumentIndexClient.Kind.BAD_RESPONSE,
                assertThrows(DocumentIndexClient.Failure.class, () -> client.delete(7)).kind());
    }

    // 업로드·삭제 연결 실패 모두 재전송 가능한 장애로 분류한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void retriesTransportFailure(boolean deletion) {
        server.expect(requestTo("http://localhost:8000/v1/index" + (deletion ? "/7" : "")))
                .andRespond(withException(new java.net.SocketTimeoutException("sensitive-detail")));
        var failure = assertThrows(DocumentIndexClient.Failure.class, () -> {
            if (deletion) {
                client.delete(7);
            } else {
                client.index(7, "title", "manual.pdf", pdf());
            }
        });
        assertEquals(DocumentIndexClient.Kind.RETRYABLE, failure.kind());
        assertNull(failure.getCause());
    }

    // 외부 전달 바이트를 확인할 작은 원본을 만든다.
    private ByteArrayResource pdf() {
        return new ByteArrayResource("%PDF-1.7".getBytes());
    }
}

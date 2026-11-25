package com.team1.portal.domain.nlp.client;

import com.team1.portal.global.config.NlpClientConfig;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class NlpSearchClientTest {
    private static final String URL = "http://localhost:8000/v1/search";

    private MockRestServiceServer server;
    private NlpSearchClient client;

    // 기존 NLP 인증 설정을 사용하고 HTTP 응답만 모의 서버로 대체한다.
    @BeforeEach
    void setUp() {
        RestClient.Builder builder = new NlpClientConfig().nlpRestClient(
                URI.create("http://localhost:8000"), "test-token", Duration.ofSeconds(3), Duration.ofSeconds(10)
        ).mutate();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new NlpSearchClient(builder.build());
    }

    // 토큰과 허용 문서 및 페이지 인자를 전달하고 NLP 계약의 snake_case 응답을 읽는다.
    @Test
    void sendsAllowedDocumentsAndReadsPassages() {
        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Service-Token", "test-token"))
                .andExpect(content().json("""
                        {"query":"정산","allowed_doc_ids":["12","15"],"limit":3,"offset":6}
                        """, JsonCompareMode.STRICT))
                .andRespond(withSuccess("""
                        {"results":[{"doc_id":"12","doc_title":"정산 안내","page":3,"quote":"원문","score":0.8123}],
                         "has_more":true,"not_indexed_doc_ids":["15"]}
                        """, MediaType.APPLICATION_JSON));

        assertEquals(new NlpSearchClient.SearchResult(
                        List.of(new NlpSearchClient.SearchHit("12", "정산 안내", 3, "원문", 0.8123)),
                        true, List.of("15")),
                client.search("정산", List.of("12", "15"), 3, 6));
        server.verify();
    }

    // 허용 목록에 없는 문서의 구절은 외부 응답 오류로 처리한다.
    @Test
    void rejectsPassagesOutsideTheAllowedDocuments() {
        server.expect(requestTo(URL)).andRespond(withSuccess("""
                {"results":[{"doc_id":"99","doc_title":"비공개 문서","page":1,"quote":"원문","score":0.9}],
                 "has_more":false,"not_indexed_doc_ids":[]}
                """, MediaType.APPLICATION_JSON));

        var error = assertThrows(BusinessException.class, () -> client.search("정산", List.of("12"), 10, 0));

        assertEquals(ErrorCode.NLP_BAD_RESPONSE, error.getErrorCode());
        server.verify();
    }
}

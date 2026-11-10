package com.team1.portal.global.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class NlpClientConfigTest {
    private final NlpClientConfig config = new NlpClientConfig();

    // NLP 전용 주소와 서비스 토큰이 실제 요청에 적용되는지 확인한다.
    @Test
    void sendsServiceTokenToConfiguredAddress() {
        RestClient.Builder builder = config.nlpRestClient(
                URI.create("http://localhost:8000"), "test-service-token",
                Duration.ofSeconds(3), Duration.ofSeconds(10)
        ).mutate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Service-Token", "test-service-token"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        String response = builder.build().post().uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{}")
                .retrieve().body(String.class);

        assertEquals("{}", response);
        server.verify();
    }

    // 토큰 미설정 상태에서는 빈 인증 헤더를 전송하지 않는지 확인한다.
    @Test
    void omitsUnconfiguredServiceToken() {
        RestClient.Builder builder = config.nlpRestClient(
                URI.create("http://localhost:8000"), "",
                Duration.ofSeconds(3), Duration.ofSeconds(10)
        ).mutate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://localhost:8000/v1/ask"))
                .andExpect(headerDoesNotExist("X-Service-Token"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        builder.build().post().uri("/v1/ask").retrieve().toBodilessEntity();

        server.verify();
    }

    // 잘못된 주소와 무제한으로 해석될 수 있는 시간 설정을 시작 시 거부한다.
    @Test
    void rejectsInvalidConnectionSettings() {
        for (String address : new String[]{"/relative", "ftp://localhost", "http://user:secret@localhost",
                "http://localhost?token=secret", "http://localhost#fragment"}) {
            assertThrows(IllegalArgumentException.class, () -> config.nlpRestClient(
                    URI.create(address), "", Duration.ofSeconds(3), Duration.ofSeconds(10)
            ));
        }
        for (Duration timeout : new Duration[]{Duration.ZERO, Duration.ofSeconds(-1)}) {
            assertThrows(IllegalArgumentException.class, () -> config.nlpRestClient(
                    URI.create("http://localhost:8000"), "", timeout, Duration.ofSeconds(10)
            ));
            assertThrows(IllegalArgumentException.class, () -> config.nlpRestClient(
                    URI.create("http://localhost:8000"), "", Duration.ofSeconds(3), timeout
            ));
        }
    }
}

package com.team1.portal.global.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class NlpClientConfigTest {
    private final NlpClientConfig config = new NlpClientConfig();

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

    // 인증정보·쿼리·프래그먼트가 섞인 주소와 지원하지 않는 프로토콜은 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {
            "/relative", "ftp://localhost", "http://user:secret@localhost",
            "http://localhost?token=secret", "http://localhost#fragment"
    })
    void rejectsInvalidBaseUrl(String address) {
        assertThrows(IllegalArgumentException.class, () -> config.nlpRestClient(
                URI.create(address), "", Duration.ofSeconds(3), Duration.ofSeconds(10)
        ));
    }

    // 연결·응답 제한 시간은 각각 양수여야 하며 0 또는 음수는 거부한다.
    @ParameterizedTest
    @CsvSource({"PT0S, PT10S", "PT-1S, PT10S", "PT3S, PT0S", "PT3S, PT-1S"})
    void rejectsNonPositiveTimeouts(String connectTimeout, String readTimeout) {
        assertThrows(IllegalArgumentException.class, () -> config.nlpRestClient(
                URI.create("http://localhost:8000"), "",
                Duration.parse(connectTimeout), Duration.parse(readTimeout)
        ));
    }
}

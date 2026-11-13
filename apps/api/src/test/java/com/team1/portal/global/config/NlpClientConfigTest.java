package com.team1.portal.global.config;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;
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

    // 실제 설정 프록시에서도 지식·질문 빈을 분리해 질문 제한 시간이 재사용되지 않게 한다.
    @Test
    void createsSeparateKnowledgeClientBean() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("nlp-test", Map.of(
                    "portal.nlp.base-url", "http://localhost:8000",
                    "portal.nlp.service-token", "test-token",
                    "portal.nlp.connect-timeout", "PT3S",
                    "portal.nlp.read-timeout", "PT10S"
            )));
            context.getBeanFactory().setConversionService(
                    new org.springframework.boot.convert.ApplicationConversionService()
            );
            context.register(NlpClientConfig.class);
            context.refresh();
            org.junit.jupiter.api.Assertions.assertNotSame(
                    context.getBean("nlpRestClient"), context.getBean("nlpKnowledgeRestClient")
            );
        }
    }

    // 지식 교체 제한 시간은 질문 제한 시간과 별개로 30초 이상을 요구한다.
    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT-1S", "PT10S", "PT29.999S"})
    void rejectsShortKnowledgeTimeout(String timeout) {
        assertThrows(IllegalArgumentException.class, () -> config.nlpKnowledgeRestClient(
                URI.create("http://localhost:8000"), "",
                Duration.ofSeconds(3), Duration.parse(timeout)
        ));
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

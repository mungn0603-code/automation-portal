package com.team1.portal.global.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class NlpClientConfig {
    // NLP 전용 주소·인증 헤더·시간 제한을 적용하며 빈 생성 시에는 접속하지 않는다.
    @Bean
    public RestClient nlpRestClient(
            @Value("${portal.nlp.base-url}") URI baseUrl,
            @Value("${portal.nlp.service-token}") String serviceToken,
            @Value("${portal.nlp.connect-timeout}") Duration connectTimeout,
            @Value("${portal.nlp.read-timeout}") Duration readTimeout
    ) {
        if (!baseUrl.isAbsolute() || baseUrl.getHost() == null
                || !("http".equalsIgnoreCase(baseUrl.getScheme())
                || "https".equalsIgnoreCase(baseUrl.getScheme()))
                || baseUrl.getUserInfo() != null
                || baseUrl.getQuery() != null || baseUrl.getFragment() != null) {
            throw new IllegalArgumentException("NLP 주소는 인증정보·쿼리·프래그먼트 없는 HTTP(S) 주소여야 합니다.");
        }
        if (connectTimeout.isZero() || connectTimeout.isNegative()
                || readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("NLP 연결·응답 제한 시간은 0보다 커야 합니다.");
        }

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);

        RestClient.Builder builder = RestClient.builder()
                .baseUrl(baseUrl.toString())
                .requestFactory(requestFactory);
        if (!serviceToken.isBlank()) {
            builder.defaultHeader("X-Service-Token", serviceToken);
        }
        return builder.build();
    }
}

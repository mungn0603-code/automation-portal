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
    // PDF 전송·추출·색인 대기를 위한 별도 응답 제한 시간을 적용한다.
    @Bean
    public RestClient nlpDocumentRestClient(
            @Value("${portal.nlp.base-url}") URI baseUrl,
            @Value("${portal.nlp.service-token}") String serviceToken,
            @Value("${portal.nlp.connect-timeout}") Duration connectTimeout,
            @Value("${portal.nlp.document-read-timeout:60s}") Duration readTimeout
    ) {
        if (readTimeout.compareTo(Duration.ofSeconds(30)) < 0) {
            throw new IllegalArgumentException("NLP 문서 색인 응답 제한 시간은 30초 이상이어야 합니다.");
        }
        return createRestClient(baseUrl, serviceToken, connectTimeout, readTimeout);
    }

    // 질문 요청과 분리해 지식 교체에 최소 30초의 응답 시간을 제공한다.
    @Bean
    public RestClient nlpKnowledgeRestClient(
            @Value("${portal.nlp.base-url}") URI baseUrl,
            @Value("${portal.nlp.service-token}") String serviceToken,
            @Value("${portal.nlp.connect-timeout}") Duration connectTimeout,
            @Value("${portal.nlp.knowledge-read-timeout:30s}") Duration readTimeout
    ) {
        if (readTimeout.compareTo(Duration.ofSeconds(30)) < 0) {
            throw new IllegalArgumentException("NLP 지식 교체 응답 제한 시간은 30초 이상이어야 합니다.");
        }
        return createRestClient(baseUrl, serviceToken, connectTimeout, readTimeout);
    }

    // NLP 전용 주소·인증 헤더·시간 제한을 적용하며 빈 생성 시에는 접속하지 않는다.
    @Bean
    public RestClient nlpRestClient(
            @Value("${portal.nlp.base-url}") URI baseUrl,
            @Value("${portal.nlp.service-token}") String serviceToken,
            @Value("${portal.nlp.connect-timeout}") Duration connectTimeout,
            @Value("${portal.nlp.read-timeout}") Duration readTimeout
    ) {
        return createRestClient(baseUrl, serviceToken, connectTimeout, readTimeout);
    }

    // 빈 메서드 간 호출 없이 공통 주소·인증·전송 설정을 구성한다.
    private RestClient createRestClient(
            URI baseUrl,
            String serviceToken,
            Duration connectTimeout,
            Duration readTimeout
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

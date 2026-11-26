package com.team1.portal.domain.nlp.client;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.Serial;

@Component
public class NlpKnowledgeClient {
    private final RestClient restClient;

    // 지식 교체 전용 제한 시간을 적용한 NLP 클라이언트를 사용한다.
    public NlpKnowledgeClient(@Qualifier("nlpKnowledgeRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    // 전체 지식을 한 번 전송하며 재시도 시점과 판 선택은 호출자가 결정한다.
    public Replacement replace(NlpKnowledgeRequest request) {
        try {
            Replacement response = restClient.put()
                    .uri("/v1/kb")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (httpRequest, httpResponse) -> {
                        throw new Failure(classify(httpResponse.getStatusCode().value()));
                    })
                    .body(Replacement.class);
            if (response == null || response.revision() == null || response.revision() != request.revision()
                    || response.intents() == null || response.intents() != request.intents().size()
                    || response.qa() == null || response.qa() != request.qa().size()
                    || response.configFingerprint() == null || response.configFingerprint().isBlank()) {
                throw new Failure(FailureKind.BAD_RESPONSE);
            }
            return response;
        } catch (ResourceAccessException exception) {
            throw new Failure(FailureKind.RETRYABLE);
        } catch (RestClientException exception) {
            throw new Failure(FailureKind.BAD_RESPONSE);
        }
    }

    // NLP 재시작이나 판 불일치를 확인하고 시드로 시작한 null 판을 그대로 반환한다.
    public Health health() {
        try {
            Health response = restClient.get()
                    .uri("/health")
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (httpRequest, httpResponse) -> {
                        throw new Failure(classify(httpResponse.getStatusCode().value()));
                    })
                    .body(Health.class);
            if (response == null || !"ok".equals(response.status())
                    || response.configFingerprint() == null || response.configFingerprint().isBlank()
                    || (response.kbRevision() != null && response.kbRevision() < 1)) {
                throw new Failure(FailureKind.BAD_RESPONSE);
            }
            return response;
        } catch (ResourceAccessException exception) {
            throw new Failure(FailureKind.RETRYABLE);
        } catch (RestClientException exception) {
            throw new Failure(FailureKind.BAD_RESPONSE);
        }
    }

    // 외부 오류 본문을 읽지 않고 HTTP 상태만으로 후속 복구 정책을 구분한다.
    private FailureKind classify(int status) {
        return switch (status) {
            case 400, 422 -> FailureKind.INVALID_KNOWLEDGE;
            case 401, 403 -> FailureKind.UNAUTHORIZED;
            case 409 -> FailureKind.STALE_REVISION;
            case 429, 500, 502, 503, 504 -> FailureKind.RETRYABLE;
            default -> FailureKind.BAD_RESPONSE;
        };
    }

    public enum FailureKind {
        INVALID_KNOWLEDGE, UNAUTHORIZED, STALE_REVISION, RETRYABLE, BAD_RESPONSE
    }

    public static class Failure extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        private final FailureKind kind;

        // 질문·지식 본문·토큰·외부 예외 원인을 보관하지 않고 실패 종류만 전달한다.
        public Failure(FailureKind kind) {
            super(kind.name());
            this.kind = kind;
        }

        // 자동 재시도 여부와 관리자 안내를 결정할 실패 종류를 반환한다.
        public FailureKind kind() {
            return kind;
        }
    }

    public record Replacement(
            Long revision, // NLP에 반영된 판

            Integer intents, // 반영된 의도 수

            Integer qa, // 반영된 Q&A 수

            @JsonProperty("config_fingerprint")
            String configFingerprint // NLP 설정 식별값
    ) {
    }

    public record Health(
            String status, // 정상 상태는 ok

            @JsonProperty("kb_revision")
            Long kbRevision, // 시드 지식으로 시작했으면 null

            @JsonProperty("config_fingerprint")
            String configFingerprint // NLP 설정 식별값
    ) {
    }
}

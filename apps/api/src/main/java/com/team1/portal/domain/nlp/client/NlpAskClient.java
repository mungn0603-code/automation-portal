package com.team1.portal.domain.nlp.client;

import com.team1.portal.domain.nlp.dto.NlpAskRequest;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Set;

@Slf4j
@Component
public class NlpAskClient {
    private static final Set<String> STATUSES = Set.of("answered", "clarify", "no_answer", "pii_warning");

    private final RestClient restClient;

    // 다른 외부 서비스 클라이언트와 섞이지 않게 NLP 전용 빈을 주입한다.
    public NlpAskClient(@Qualifier("nlpRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    // 문맥·안내 횟수의 중복 갱신을 막기 위해 실패한 질문을 자동 재전송하지 않는다.
    public NlpAskResponse ask(NlpAskRequest request) {
        try {
            NlpAskResponse response = restClient.post()
                    .uri("/v1/ask")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (httpRequest, httpResponse) -> {
                        // 외부 오류 본문에는 질문·토큰이 있을 수 있어 읽거나 예외 원인으로 보관하지 않는다.
                        int status = httpResponse.getStatusCode().value();
                        log.warn("NLP /v1/ask status={}", status);
                        if (status == 429 || status == 503) {
                            throw new BusinessException(ErrorCode.NLP_UNAVAILABLE);
                        }
                        if (status == 504) {
                            throw new BusinessException(ErrorCode.NLP_TIMEOUT);
                        }
                        throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
                    })
                    .body(NlpAskResponse.class);
            validateResponse(request, response);
            return response;
        } catch (ResourceAccessException exception) {
            ErrorCode code = isTimeout(exception) ? ErrorCode.NLP_TIMEOUT : ErrorCode.NLP_UNAVAILABLE;
            throw new BusinessException(code);
        } catch (RestClientException exception) {
            // JSON 파싱 오류에도 외부 본문·내부 예외 메시지를 공통 오류로 전달하지 않는다.
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
    }

    // 원인에 포함된 실제 시간 초과 타입으로 연결 실패와 제한 시간 초과를 구분한다.
    private boolean isTimeout(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    // 저장용 마스킹 질문과 상태별 필수 구조를 확인해 불완전한 응답을 정상 답변으로 쓰지 않는다.
    private void validateResponse(NlpAskRequest request, NlpAskResponse response) {
        if (response == null || response.status() == null || !STATUSES.contains(response.status())
                || response.maskedQuery() == null || response.maskedQuery().isBlank()
                || response.candidates() == null || response.intents() == null) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
        if (response.contextUsed() && !"clarify".equals(response.status())) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
        if ("answered".equals(response.status())) {
            if (response.answer() == null && !request.candidateSelected()) {
                throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
            }
        } else if (response.answer() != null) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
        if ("clarify".equals(response.status())) {
            if (response.candidates().isEmpty()
                    || response.candidates().stream().anyMatch(candidate -> candidate == null)) {
                throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
            }
        } else if (!response.candidates().isEmpty()) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
    }
}

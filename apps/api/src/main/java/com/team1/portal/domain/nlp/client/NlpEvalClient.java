package com.team1.portal.domain.nlp.client;

import com.team1.portal.domain.nlp.dto.NlpEvalRequest;
import com.team1.portal.domain.nlp.dto.NlpEvalResponse;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.List;

@Slf4j
@Component
public class NlpEvalClient {
    private final RestClient restClient;

    // ponytail: 평가는 질문 최대 200건을 한 요청으로 재므로 문서 색인용 긴 응답 제한 시간(기본 60초)을 같이 쓴다.
    // 평가가 그보다 길어지면 전용 제한 시간 설정을 따로 둔다.
    public NlpEvalClient(@Qualifier("nlpDocumentRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    // 평가 CSV를 그대로 넘기고 응답 구조만 확인한다. 외부 오류 본문은 읽지 않는다.
    public NlpEvalResponse evaluate(NlpEvalRequest request) {
        try {
            NlpEvalResponse response = restClient.post()
                    .uri("/v1/eval")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (httpRequest, httpResponse) -> {
                        int status = httpResponse.getStatusCode().value();
                        log.warn("NLP /v1/eval status={}", status);
                        throw switch (status) {
                            case 400, 422 -> new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(
                                    new ErrorResponse.FieldError("csv",
                                            "question, intent 열이 있는 CSV이고 질문은 1~200건이어야 합니다.")));
                            case 429, 503 -> new BusinessException(ErrorCode.NLP_UNAVAILABLE);
                            case 504 -> new BusinessException(ErrorCode.NLP_TIMEOUT);
                            default -> new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
                        };
                    })
                    .body(NlpEvalResponse.class);
            if (response == null || response.rows() == null || response.unknownIntents() == null
                    || response.rows().stream().anyMatch(row -> row == null || row.top3() == null)) {
                throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
            }
            return response;
        } catch (ResourceAccessException exception) {
            throw new BusinessException(isTimeout(exception) ? ErrorCode.NLP_TIMEOUT : ErrorCode.NLP_UNAVAILABLE);
        } catch (RestClientException exception) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
    }

    // 응답 제한 시간 초과를 연결 실패와 구분한다. 질문 수를 줄이면 되는 경우라 안내가 다르다.
    private boolean isTimeout(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }
}

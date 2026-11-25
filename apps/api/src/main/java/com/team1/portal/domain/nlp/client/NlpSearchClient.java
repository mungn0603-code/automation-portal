package com.team1.portal.domain.nlp.client;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.List;
import java.util.Set;

@Component
public class NlpSearchClient {
    private final RestClient restClient;

    // 검색에는 질문과 같은 NLP 서비스 인증과 HTTP 제한 시간을 사용한다.
    public NlpSearchClient(@Qualifier("nlpRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    // 허용 문서만 검색하도록 전달하고 외부 오류 본문이나 검색어를 공통 오류에 포함하지 않는다.
    public SearchResult search(
            String query, // 사용자 검색어
            List<String> documentIds, // 열람 권한과 색인 상태를 검사한 문서 ID
            int limit, // 최대 구절 수
            int offset // 앞에서 건너뛸 구절 수
    ) {
        try {
            var result = restClient.post()
                    .uri("/v1/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(new SearchPayload(query, documentIds, limit, offset))
                    .retrieve()
                    .onStatus(status -> !status.is2xxSuccessful(), (request, response) -> {
                        throw new BusinessException(switch (response.getStatusCode().value()) {
                            case 429, 503 -> ErrorCode.NLP_UNAVAILABLE;
                            case 504 -> ErrorCode.NLP_TIMEOUT;
                            default -> ErrorCode.NLP_BAD_RESPONSE;
                        });
                    })
                    .body(SearchResult.class);
            validate(result, Set.copyOf(documentIds), limit);
            return result;
        } catch (ResourceAccessException exception) {
            throw new BusinessException(isTimeout(exception) ? ErrorCode.NLP_TIMEOUT : ErrorCode.NLP_UNAVAILABLE);
        } catch (RestClientException exception) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
    }

    // 허용 범위를 벗어났거나 필수 필드가 빠진 응답은 구절을 노출하기 전에 거부한다.
    private void validate(SearchResult result, Set<String> allowed, int limit) {
        if (result == null || result.results() == null || result.results().size() > limit
                || result.hasMore() == null || result.notIndexedDocumentIds() == null
                || result.results().stream().anyMatch(row -> row == null || row.documentId() == null
                        || !allowed.contains(row.documentId()) || row.page() == null || row.page() < 1
                        || row.documentTitle() == null || row.quote() == null || row.quote().isBlank()
                        || row.score() == null || !Double.isFinite(row.score()))
                || result.notIndexedDocumentIds().stream().anyMatch(id -> id == null || !allowed.contains(id))) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
    }

    // 소켓·HTTP 응답 제한 시간을 연결 실패와 구분한다.
    private boolean isTimeout(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    private record SearchPayload(
            String query, // 사용자 검색어

            @JsonProperty("allowed_doc_ids")
            List<String> allowedDocumentIds, // 검색 가능한 파일 ID

            int limit, // 최대 구절 수

            int offset // 앞에서 건너뛸 구절 수
    ) {
    }

    public record SearchResult(
            List<SearchHit> results, // NLP의 유사도순 구절

            @JsonProperty("has_more")
            Boolean hasMore, // 다음 구절 존재 여부

            @JsonProperty("not_indexed_doc_ids")
            List<String> notIndexedDocumentIds // NLP에 색인이 없는 허용 문서
    ) {
    }

    public record SearchHit(
            @JsonProperty("doc_id")
            String documentId, // 문서 ID

            @JsonProperty("doc_title")
            String documentTitle, // 색인 시 제목

            Integer page, // 1부터 시작하는 쪽 번호

            String quote, // PDF 원문 구절

            Double score // NLP 검색 유사도
    ) {
    }
}

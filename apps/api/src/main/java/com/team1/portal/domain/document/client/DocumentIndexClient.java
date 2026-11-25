package com.team1.portal.domain.document.client;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.Serial;
import java.nio.charset.StandardCharsets;

@Component
public class DocumentIndexClient {
    private final RestClient client;
    private final ObjectMapper mapper;

    // 문서 색인은 질문 제한 시간과 분리한 서비스 인증 클라이언트를 사용한다.
    public DocumentIndexClient(@Qualifier("nlpDocumentRestClient") RestClient client, ObjectMapper mapper) {
        this.client = client;
        this.mapper = mapper;
    }

    // DB 문서 ID·제목·PDF 원본을 전달하고 검증된 전체 쪽수를 반환한다.
    public int index(long id, String title, String filename, Resource resource) {
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("doc_id", Long.toString(id));
        body.add("title", title);
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDisposition(ContentDisposition.formData().name("file")
                .filename(filename, StandardCharsets.UTF_8).build());
        body.add("file", new HttpEntity<>(resource, headers));
        try {
            var response = client.post().uri("/v1/index").contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(body).retrieve().onStatus(status -> !status.is2xxSuccessful(), (request, result) -> {
                        throw failure(result);
                    }).body(Indexed.class);
            if (response == null || !Long.toString(id).equals(response.docId())
                    || response.pages() == null || response.pages() < 1
                    || response.chunks() == null || response.chunks() < 1) {
                throw new Failure(Kind.BAD_RESPONSE);
            }
            return response.pages();
        } catch (ResourceAccessException exception) {
            throw new Failure(Kind.RETRYABLE);
        } catch (RestClientException exception) {
            throw new Failure(Kind.BAD_RESPONSE);
        }
    }

    // 이미 없는 색인은 완료로 처리해 삭제 재전송을 안전하게 수행한다.
    public void delete(long id) {
        try {
            client.delete().uri("/v1/index/{id}", id).exchange((request, response) -> {
                if (response.getStatusCode().value() == 404) {
                    return null;
                }
                if (!response.getStatusCode().is2xxSuccessful()) {
                    throw failure(response);
                }
                var body = response.bodyTo(Deleted.class);
                if (body == null || !Long.toString(id).equals(body.docId()) || !Boolean.TRUE.equals(body.deleted())) {
                    throw new Failure(Kind.BAD_RESPONSE);
                }
                return null;
            });
        } catch (ResourceAccessException exception) {
            throw new Failure(Kind.RETRYABLE);
        } catch (RestClientException exception) {
            throw new Failure(Kind.BAD_RESPONSE);
        }
    }

    // 오류 원문은 보존하지 않고 제한된 오류 코드만 분류한다.
    private Failure failure(ClientHttpResponse response) throws IOException {
        int status = response.getStatusCode().value();
        if (status == 422) {
            try {
                String code = mapper.readTree(response.getBody().readNBytes(4096)).path("code").asString();
                if ("NO_TEXT".equals(code)) {
                    return new Failure(Kind.NO_TEXT);
                }
                if ("INVALID_FILE".equals(code)) {
                    return new Failure(Kind.INVALID_FILE);
                }
            } catch (RuntimeException exception) {
                return new Failure(Kind.BAD_RESPONSE);
            }
        }
        return new Failure(switch (status) {
            case 401, 403 -> Kind.UNAUTHORIZED;
            case 429, 500, 502, 503, 504 -> Kind.RETRYABLE;
            default -> Kind.BAD_RESPONSE;
        });
    }

    public enum Kind {
        INVALID_FILE, NO_TEXT, UNAUTHORIZED, BAD_RESPONSE, RETRYABLE
    }

    public static class Failure extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        private final Kind kind;

        // 외부 본문·토큰·내부 예외 원인을 남기지 않는다.
        public Failure(Kind kind) {
            super(kind.name());
            this.kind = kind;
        }

        // 후속 재시도 정책에 사용할 실패 종류를 반환한다.
        public Kind kind() {
            return kind;
        }
    }

    public record Indexed(
            @JsonProperty("doc_id")
            String docId, // 색인한 DB 문서 ID

            Integer pages, // PDF 쪽수

            Integer chunks // 검색 구절 수
    ) {
    }

    public record Deleted(
            @JsonProperty("doc_id")
            String docId, // 삭제한 DB 문서 ID

            Boolean deleted // 삭제 성공 여부
    ) {
    }
}

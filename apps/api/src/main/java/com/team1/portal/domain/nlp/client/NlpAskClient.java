package com.team1.portal.domain.nlp.client;

import com.team1.portal.domain.nlp.dto.NlpAskRequest;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class NlpAskClient {
    private final RestClient restClient;

    // 다른 외부 서비스 클라이언트와 섞이지 않게 NLP 전용 빈을 주입한다.
    public NlpAskClient(@Qualifier("nlpRestClient") RestClient restClient) {
        this.restClient = restClient;
    }

    // 문맥·안내 횟수의 중복 갱신을 막기 위해 실패한 질문을 자동 재전송하지 않는다.
    public NlpAskResponse ask(NlpAskRequest request) {
        NlpAskResponse response = restClient.post()
                .uri("/v1/ask")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(NlpAskResponse.class);
        if (response == null) {
            throw new IllegalStateException("NLP 질문 응답 본문이 없습니다.");
        }
        return response;
    }
}

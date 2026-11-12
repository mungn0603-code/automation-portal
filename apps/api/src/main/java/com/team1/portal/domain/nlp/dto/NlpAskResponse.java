package com.team1.portal.domain.nlp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record NlpAskResponse(
        String status, // answered / clarify / no_answer / pii_warning

        Evidence answer, // 즉답 근거. 후보 선택 알림에서는 answered여도 null

        List<Evidence> candidates, // 되묻기 근거 후보. NLP가 반환한 순서 유지

        String intent, // 답한 근거의 의도. 문서 근거이면 null 가능

        Double confidence, // 현재 질문의 최고점. 선택 알림에서는 null 가능

        List<IntentRank> intents, // 평가·기록용 상위 의도. 화면 표시용 아님

        Guide guide, // 후속 안내. 안내가 없으면 null

        @JsonProperty("masked_query")
        String maskedQuery, // 저장에 사용할 개인정보가 가려진 현재 질문

        @JsonProperty("context_used")
        boolean contextUsed // 직전 문맥을 사용했으면 true. status는 clarify
) {
    public record Evidence(
            String type, // QA / DOC / SCREEN

            String label, // 후보 표시 이름

            String text, // QA 등록 답변. 나머지 종류에서는 null

            @JsonProperty("doc_title")
            String docTitle, // 출처 문서명. 화면 근거에서는 null

            Integer page, // 출처 쪽. 해당 없으면 null

            String quote, // 출처 원문 구절. 출처가 없으면 null

            @JsonProperty("doc_id")
            String docId, // 문서 열람용 ID. 출처가 없거나 권한 밖이면 null

            String path, // SCREEN 화면 경로. 나머지 종류에서는 null

            @JsonProperty("qa_key")
            String qaKey, // QA 식별 키. 나머지 종류에서는 null

            String intent, // 연결된 의도. 문서 구절이면 null

            Double score // 근거 점수. 화면 표시용 아님
    ) {
    }

    public record IntentRank(
            String intent, // 의도 식별 키

            String name, // 의도 이름

            Double confidence // 의도 점수. 화면 표시용 아님
    ) {
    }

    public record Guide(
            String kind, // more / rephrase / contact

            String text // NLP가 제공한 안내 문구
    ) {
    }
}

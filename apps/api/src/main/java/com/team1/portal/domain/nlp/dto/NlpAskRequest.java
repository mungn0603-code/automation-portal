package com.team1.portal.domain.nlp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record NlpAskRequest(
        String query, // 현재 질문 원문. 저장·로그 출력하지 않고 NLP로만 전달

        @JsonProperty("allowed_doc_ids")
        List<String> allowedDocIds, // Spring이 계산한 열람 가능 문서 ID. 빈 목록은 허용 없음

        @JsonProperty("allowed_qa_keys")
        List<String> allowedQaKeys, // Spring이 계산한 열람 가능 Q&A 키. 빈 목록은 허용 없음

        @JsonProperty("conversation_id")
        String conversationId, // 채팅창별 식별자. null이면 문맥을 연결하지 않음

        @JsonProperty("none_selected")
        boolean noneSelected, // 해당 없음 선택 알림

        @JsonProperty("candidate_selected")
        boolean candidateSelected // 후보 선택 알림. 해당 없음과 동시에 true 불가
) {
    // 누락된 허용 목록은 전체 허용으로 해석하지 않고 빈 목록으로 고정한다.
    public NlpAskRequest {
        allowedDocIds = allowedDocIds == null ? List.of() : List.copyOf(allowedDocIds);
        allowedQaKeys = allowedQaKeys == null ? List.of() : List.copyOf(allowedQaKeys);
        if (noneSelected && candidateSelected) {
            throw new IllegalArgumentException("후보 선택과 해당 없음을 동시에 알릴 수 없습니다.");
        }
    }
}

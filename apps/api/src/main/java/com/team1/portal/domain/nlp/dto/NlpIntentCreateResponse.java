package com.team1.portal.domain.nlp.dto;

public record NlpIntentCreateResponse(
        String id, // 생성한 의도 ID

        long revision // 저장 후 전체 지식 판
) {
}

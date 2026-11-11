package com.team1.portal.domain.nlp.dto;

public record NlpQaCreateResponse(
        String id, // 생성한 Spring Q&A ID

        long revision // 저장 후 전체 지식 판
) {
}

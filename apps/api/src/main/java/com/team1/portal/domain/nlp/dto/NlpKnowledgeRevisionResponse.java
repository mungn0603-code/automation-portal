package com.team1.portal.domain.nlp.dto;

import java.time.Instant;

public record NlpKnowledgeRevisionResponse(
        long revision, // Spring 원본 지식 판. 초기값 1, NLP 반영 판과 구분

        Instant updatedAt // 판 생성·변경 시각
) {
}

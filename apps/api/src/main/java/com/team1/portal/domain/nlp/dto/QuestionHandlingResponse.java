package com.team1.portal.domain.nlp.dto;

import java.time.Instant;

public record QuestionHandlingResponse(
        String id, // 처리한 질문 기록 ID

        String handledBy, // 최초 처리 관리자 ID. 중복 요청에도 유지

        Instant handledAt // 최초 처리 시각. 중복 요청에도 유지
) {
}

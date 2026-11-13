package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record NlpIntentExamplesResponse(
        String intentId, // 예시를 조회한 의도 ID

        List<Example> items, // ID 오름차순의 예시 질문

        int page, // 현재 페이지

        int size, // 페이지당 항목 수

        long totalElements, // 해당 의도의 전체 예시 수

        int totalPages // 해당 의도의 전체 페이지 수
) {
    // 응답 생성 후 예시 목록이 바뀌지 않도록 복사한다.
    public NlpIntentExamplesResponse {
        items = List.copyOf(items);
    }

    @Schema(name = "NlpIntentExample")
    public record Example(
            String id, // Spring 예시 ID

            String example // 예시 질문 원문
    ) {
    }
}

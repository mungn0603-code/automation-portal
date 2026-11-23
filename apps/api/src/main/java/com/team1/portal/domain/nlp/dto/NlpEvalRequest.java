package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record NlpEvalRequest(
        @NotBlank
        @Size(max = 200_000)
        @Schema(description = "question, intent 열이 있는 CSV 원문. 질문 200건까지")
        String csv // 화면에서 읽은 평가 CSV. NLP가 열·건수를 다시 검사한다
) {
}

package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

public record QuestionRetentionRequest(
        @NotNull
        @PositiveOrZero
        @Schema(description = "조회한 설정 버전", example = "0")
        Long version, // 동시 변경을 확인할 현재 설정 버전

        @Positive
        @Schema(description = "보관 일수. 생략·null이면 삭제 안 함", nullable = true)
        Integer retentionDays // null은 무기한 보관, 양수는 보관 일수
) {
}

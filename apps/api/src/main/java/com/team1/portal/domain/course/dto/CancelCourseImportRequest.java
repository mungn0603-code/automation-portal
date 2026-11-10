package com.team1.portal.domain.course.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record CancelCourseImportRequest(
        @NotNull
        @PositiveOrZero
        @Schema(description = "마지막으로 조회한 가져오기 작업 version", example = "0")
        Long version // 과정 version과 구분하며 필수 0 이상
) {
}

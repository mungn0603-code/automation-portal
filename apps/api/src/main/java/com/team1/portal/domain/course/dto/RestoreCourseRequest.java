package com.team1.portal.domain.course.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record RestoreCourseRequest(
        @NotNull
        @PositiveOrZero
        @Schema(description = "보관 과정 상세에서 조회한 version", example = "1")
        Long version // 복원할 과정의 현재 버전
) {
    // 복원 요청에 일정·배정 등 다른 변경을 섞지 못하도록 거부한다.
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 과정 복원 필드입니다.");
    }
}

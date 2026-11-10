package com.team1.portal.domain.course.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record CorrectCourseEndDateRequest(
        @NotNull
        @PositiveOrZero
        @Schema(description = "현재 과정 version", example = "0")
        Long version, // 과정 버전

        @NotNull
        @Pattern(regexp = "[0-9]{4}-[0-9]{2}-[0-9]{2}", message = "YYYY-MM-DD 형식으로 입력해 주세요.")
        @Schema(description = "정정할 종료일", example = "2027-04-30")
        String endDate, // 시작일 이상인 새 종료일

        @NotBlank
        @Size(max = 1000)
        @Schema(description = "공백 제거 후 1~1000자 정정 사유")
        String reason // 감사 이력에 보존할 필수 사유
) {
    // 정정 사유의 앞뒤 공백을 제거한 후 검증·저장
    public CorrectCourseEndDateRequest {
        reason = reason == null ? null : reason.strip();
    }

    // 종료일 정정 요청에 다른 과정 필드를 섞어 변경하지 못하도록 거부
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 종료일 정정 필드입니다.");
    }
}

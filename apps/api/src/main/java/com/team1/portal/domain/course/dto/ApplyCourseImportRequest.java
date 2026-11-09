package com.team1.portal.domain.course.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.List;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ApplyCourseImportRequest(
        @NotNull
        @PositiveOrZero
        Long version, // 최초 적용 요청의 작업 버전

        @NotNull
        List<@NotBlank String> confirmedWarningKeys // 경고가 없어도 필수 빈 배열
) {
    // 중복 검증 전 원래 목록을 유지하고 외부 변경 방지
    public ApplyCourseImportRequest {
        confirmedWarningKeys = confirmedWarningKeys == null ? null
                : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(confirmedWarningKeys));
    }

    // 오류 행 건너뛰기 등 계약에 없는 옵션을 거부
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 CSV 적용 필드입니다.");
    }
}

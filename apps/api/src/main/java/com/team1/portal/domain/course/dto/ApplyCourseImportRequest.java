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
        @Schema(description = "미리보기 응답 job.version을 그대로 전송. 동일 적용 재전송도 최초 요청의 값을 유지")
        Long version, // 최초 적용 요청의 작업 버전

        @NotNull
        @Schema(description = "사용자가 메시지를 확인한 경고의 key를 해석·조립하지 않고 그대로 전송. requiredWarningKeys와 중복 없이 일치해야 하며 경고가 없으면 []")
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

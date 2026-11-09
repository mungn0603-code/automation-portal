package com.team1.portal.domain.course.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Getter;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public class UpdateCourseScheduleRequest {
    @NotNull
    @PositiveOrZero
    @Schema(description = "현재 과정 version", example = "0")
    private Long version;

    @Pattern(regexp = "[0-9]{4}-[0-9]{2}-[0-9]{2}", message = "YYYY-MM-DD 형식으로 입력해 주세요.")
    @Schema(description = "새 시작일. 생략은 유지, null은 거부", example = "2027-02-01")
    private String startDate;

    @Pattern(regexp = "[0-9]{4}-[0-9]{2}-[0-9]{2}", message = "YYYY-MM-DD 형식으로 입력해 주세요.")
    @Schema(description = "새 종료일. 생략은 유지, null은 거부", example = "2027-04-30")
    private String endDate;

    // 현재 과정 버전을 바인딩하며 실제 충돌 여부는 잠금 안에서 검사
    public void setVersion(Long version) {
        this.version = version;
    }

    // 날짜 생략과 명시적 null을 구분하기 위해 null 입력은 역직렬화 단계에서 거부
    @JsonSetter(nulls = Nulls.FAIL)
    public void setStartDate(String startDate) {
        this.startDate = startDate;
    }

    // 종료일도 생략은 유지하고 명시적 null은 거부
    @JsonSetter(nulls = Nulls.FAIL)
    public void setEndDate(String endDate) {
        this.endDate = endDate;
    }

    // 일정 API를 이름·정원·배정 등 다른 필드의 변경 경로로 사용하지 못하게 제한
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 일정 변경 필드입니다.");
    }
}

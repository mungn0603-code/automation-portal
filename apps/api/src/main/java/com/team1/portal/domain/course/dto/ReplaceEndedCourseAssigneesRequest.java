package com.team1.portal.domain.course.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ReplaceEndedCourseAssigneesRequest(
        @NotNull
        @PositiveOrZero
        Long version, // 현재 과정 버전

        @NotNull
        List<@NotNull @Valid CourseAssignees> assignees, // 종료 과정의 전체 배정

        @NotBlank
        @Size(max = 1000)
        String reason // 공백 제거 후 1~1000자 필수 교체 사유
) {
    // 정정 사유를 정규화하고 목록은 검증 전 상태 그대로 불변 복사
    public ReplaceEndedCourseAssigneesRequest {
        assignees = assignees == null ? null : Collections.unmodifiableList(new ArrayList<>(assignees));
        reason = reason == null ? null : reason.strip();
    }

    // 종료 과정에서도 일정·조직 등 다른 필드 변경으로 확대하지 않음
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 종료 과정 배정 변경 필드입니다.");
    }
}

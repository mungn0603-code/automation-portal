package com.team1.portal.domain.course.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ReplaceCourseAssigneesRequest(
        @NotNull
        @PositiveOrZero
        Long version, // 현재 과정 버전

        @NotNull
        List<@NotNull @Valid CourseAssignees> assignees // 전체 배정, []는 전체 해제
) {
    // null 원소 검증은 Bean Validation에 맡기고 목록의 외부 변경만 방지
    public ReplaceCourseAssigneesRequest {
        assignees = assignees == null ? null : Collections.unmodifiableList(new ArrayList<>(assignees));
    }

    // 전체 배정과 버전 이외의 필드는 지원하지 않음
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 배정 변경 필드입니다.");
    }
}

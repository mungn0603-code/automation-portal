package com.team1.portal.domain.course.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.time.LocalDate;
import java.util.List;

public record CreateCourseRequest(
        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "활성 사업 ID", example = "1")
        String businessId, // 과정이 속한 사업

        @NotBlank
        @Size(max = 100)
        @Schema(description = "시스템 전체에서 고유한 외부 키", example = "C-EXAMPLE-01")
        String externalKey, // CSV에서도 같은 과정을 식별할 키

        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "활성 조직 ID", example = "1")
        String orgUnitId, // 과정 담당 조직

        @NotBlank
        @Size(max = 255)
        @Schema(description = "과정명", example = "예시 과정 1")
        String name, // 화면에 표시할 과정 이름

        @NotNull
        @Schema(description = "과정 시작일", example = "2027-01-31")
        LocalDate startDate, // 장단기·월 주기 계산의 시작일

        @NotNull
        @Schema(description = "과정 종료일. 시작일 이상", example = "2027-03-31")
        LocalDate endDate, // 양끝 포함 기간의 종료일

        @PositiveOrZero
        @Schema(description = "정원. null은 미지정", example = "30")
        Integer capacity, // 0 이상, null이면 정원 미지정

        @Schema(description = "영역별 공동 담당 배정. 생략·빈 배열은 미배정")
        List<@NotNull @Valid CourseAssignees> assignees // 신규 배정 목록, 생략 시 []
) {
    // 식별 키·과정명의 공백을 정리하고 배정 생략값을 빈 목록으로 통일
    public CreateCourseRequest {
        externalKey = externalKey == null ? null : externalKey.strip();
        name = name == null ? null : name.strip();
        assignees = assignees == null ? List.of() : java.util.Collections.unmodifiableList(
                new java.util.ArrayList<>(assignees)
        );
    }

}

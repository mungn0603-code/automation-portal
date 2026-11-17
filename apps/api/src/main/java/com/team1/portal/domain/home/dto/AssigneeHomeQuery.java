package com.team1.portal.domain.home.dto;

import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;

public record AssigneeHomeQuery(
        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "선택한 활성 사업 ID", example = "1")
        String businessId, // 선택한 활성 사업

        @Pattern(regexp = "mine|all")
        @Schema(description = "mine은 내 배정 영역, all은 내 배정 과정의 조회 가능 영역", defaultValue = "mine")
        String scope, // 생략 시 mine, all도 현재 조회 권한 안에서만 집계

        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        @Schema(description = "선택일. 생략 시 KST 오늘")
        LocalDate selectedDate, // 생략 시 KST 오늘

        @DateTimeFormat(pattern = "yyyy-MM")
        @Schema(description = "달력 연월 YYYY-MM. 생략 시 선택일의 연월")
        YearMonth month, // 생략 시 선택일의 연월

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "과정 목록에만 적용할 과정 ID")
        String courseId, // 과정 목록에만 적용하며 나머지 집계는 유지

        @Pattern(regexp = "deadline|name")
        @Schema(description = "과정 정렬: 다음 내 업무 마감순 또는 이름순", defaultValue = "deadline")
        String courseSort, // 다음 내 업무 마감순 또는 과정명순

        @Min(0)
        @Schema(description = "과정 페이지, 0부터 시작", defaultValue = "0")
        Integer coursePage, // 생략 시 0

        @Min(1)
        @Max(100)
        @Schema(description = "과정 페이지 크기, 1~100", defaultValue = "20")
        Integer courseSize, // 생략 시 20

        @Min(0)
        @Schema(description = "알림 페이지, 0부터 시작", defaultValue = "0")
        Integer alertPage, // 생략 시 0

        @Min(1)
        @Max(100)
        @Schema(description = "알림 페이지 크기, 1~100", defaultValue = "20")
        Integer alertSize // 생략 시 20
) {
    // 선택 값의 기본값을 지정하며 날짜는 서비스의 동일한 KST 시각으로 정한다.
    public AssigneeHomeQuery {
        scope = scope == null ? "mine" : scope;
        courseSort = courseSort == null ? "deadline" : courseSort;
        coursePage = coursePage == null ? 0 : coursePage;
        courseSize = courseSize == null ? 20 : courseSize;
        alertPage = alertPage == null ? 0 : alertPage;
        alertSize = alertSize == null ? 20 : alertSize;
    }

    // 기존 할 일과 같은 ID 범위를 검사하고 목록별 페이지 초과를 구분한다.
    public void validateFilters() {
        new TaskQuery(businessId, scope, courseId, null, null, null, null, 0, 20, null).validateFilters();
        validatePage(coursePage, courseSize, "coursePage");
        validatePage(alertPage, alertSize, "alertPage");
    }

    // 요청 내 모든 집계의 오늘 날짜를 KST로 통일한다.
    public LocalDate today(Clock clock) {
        return LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
    }

    // 페이지 오프셋은 정수 범위 안에서만 허용한다.
    private static void validatePage(int page, int size, String field) {
        if ((long) page * size > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new ErrorResponse.FieldError(field, "조회 가능한 페이지 범위를 초과했습니다.")));
        }
    }
}

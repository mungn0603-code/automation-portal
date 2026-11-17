package com.team1.portal.domain.home.dto;

import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

public record LeaderHomeQuery(
        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "선택한 활성 사업 ID")
        String businessId, // 집계할 활성 사업

        @Min(0)
        @Schema(description = "알림 페이지, 0부터 시작", defaultValue = "0")
        Integer alertPage, // 알림 페이지, 생략 시 0

        @Min(1)
        @Max(100)
        @Schema(description = "알림 페이지 크기, 1~100", defaultValue = "20")
        Integer alertSize, // 알림 페이지 크기, 생략 시 20

        @Min(0)
        @Schema(description = "확인 대기 페이지, 0부터 시작", defaultValue = "0")
        Integer reviewPage, // 확인 대기 페이지, 생략 시 0

        @Min(1)
        @Max(100)
        @Schema(description = "확인 대기 페이지 크기, 1~100", defaultValue = "20")
        Integer reviewSize, // 확인 대기 페이지 크기, 생략 시 20

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "과정 목록에만 적용할 선택 과정 ID")
        String courseId, // 과정 목록에만 적용할 선택 과정, 생략 시 전체

        @Pattern(regexp = "deadline|name")
        @Schema(description = "과정 정렬: 다음 마감순 또는 이름순", defaultValue = "deadline")
        String courseSort, // 다음 마감순 또는 이름순, 생략 시 deadline

        @Min(0)
        @Schema(description = "과정 페이지, 0부터 시작", defaultValue = "0")
        Integer coursePage, // 과정 페이지, 생략 시 0

        @Min(1)
        @Max(100)
        @Schema(description = "과정 페이지 크기, 1~100", defaultValue = "20")
        Integer courseSize, // 과정 페이지 크기, 생략 시 20

        @Min(0)
        @Schema(description = "처리 기록 페이지, 0부터 시작", defaultValue = "0")
        Integer recordPage, // 처리 기록 페이지, 생략 시 0

        @Min(1)
        @Max(100)
        @Schema(description = "처리 기록 페이지 크기, 1~100", defaultValue = "20")
        Integer recordSize // 처리 기록 페이지 크기, 생략 시 20
) {
    // 목록별 페이지와 과정 정렬 기본값을 적용한다.
    public LeaderHomeQuery {
        alertPage = alertPage == null ? 0 : alertPage;
        alertSize = alertSize == null ? 20 : alertSize;
        reviewPage = reviewPage == null ? 0 : reviewPage;
        reviewSize = reviewSize == null ? 20 : reviewSize;
        courseSort = courseSort == null ? "deadline" : courseSort;
        coursePage = coursePage == null ? 0 : coursePage;
        courseSize = courseSize == null ? 20 : courseSize;
        recordPage = recordPage == null ? 0 : recordPage;
        recordSize = recordSize == null ? 20 : recordSize;
    }

    // 사업·과정 ID와 각 목록의 오프셋을 조회 전에 검사한다.
    public void validateFilters() {
        new TaskQuery(businessId, "all", courseId, null, null, null, null, 0, 20, null).validateFilters();
        if ((long) alertPage * alertSize > Integer.MAX_VALUE
                || (long) reviewPage * reviewSize > Integer.MAX_VALUE
                || (long) coursePage * courseSize > Integer.MAX_VALUE
                || (long) recordPage * recordSize > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
    }
}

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
        Integer alertPage, // 알림 페이지, 생략 시 0

        @Min(1)
        @Max(100)
        Integer alertSize, // 알림 페이지 크기, 생략 시 20

        @Min(0)
        Integer reviewPage, // 확인 대기 페이지, 생략 시 0

        @Min(1)
        @Max(100)
        Integer reviewSize // 확인 대기 페이지 크기, 생략 시 20
) {
    // 두 목록의 페이지 기본값을 각각 적용한다.
    public LeaderHomeQuery {
        alertPage = alertPage == null ? 0 : alertPage;
        alertSize = alertSize == null ? 20 : alertSize;
        reviewPage = reviewPage == null ? 0 : reviewPage;
        reviewSize = reviewSize == null ? 20 : reviewSize;
    }

    // 사업 ID와 두 목록의 오프셋을 조회 전에 검사한다.
    public void validateFilters() {
        new TaskQuery(businessId, "all", null, null, null, null, null, 0, 20).validateFilters();
        if ((long) alertPage * alertSize > Integer.MAX_VALUE
                || (long) reviewPage * reviewSize > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
    }
}

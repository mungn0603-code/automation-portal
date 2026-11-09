package com.team1.portal.domain.task.dto;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import java.util.List;

public record TaskActionQuery(
        @Min(0)
        @Schema(description = "0부터 시작하는 페이지", defaultValue = "0")
        Integer page, // 생략 시 첫 페이지
        @Min(1) @Max(100)
        @Schema(description = "페이지당 이력 수, 1~100", defaultValue = "20")
        Integer size // 생략 시 20개
) {
    // 생략한 페이지 조건을 기본값으로 정규화
    public TaskActionQuery {
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
    }

    // SQL 페이지 시작 위치가 지원 범위를 넘는 요청을 거부
    public void validateOffset() {
        if ((long) page * size > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new ErrorResponse.FieldError("page", "조회 가능한 페이지 범위를 초과했습니다.")));
        }
    }
}

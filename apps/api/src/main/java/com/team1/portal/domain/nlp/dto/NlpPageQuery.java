package com.team1.portal.domain.nlp.dto;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import java.util.List;

public record NlpPageQuery(
        @Min(0)
        @Schema(description = "0부터 시작하는 페이지", defaultValue = "0")
        Integer page, // 생략하면 첫 페이지

        @Min(1)
        @Max(100)
        @Schema(description = "페이지당 항목 수, 1~100", defaultValue = "20")
        Integer size // 생략하면 20개
) {
    // 관리 목록의 기본 페이지 조건을 적용한다.
    public NlpPageQuery {
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
    }

    // 기존 관리 목록과 같은 조회 오프셋 범위를 적용한다.
    public void validate() {
        if ((long) page * size > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new ErrorResponse.FieldError("page", "조회 가능한 페이지 범위를 초과했습니다.")));
        }
    }
}

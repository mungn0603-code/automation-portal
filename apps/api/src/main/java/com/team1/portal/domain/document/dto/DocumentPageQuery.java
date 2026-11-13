package com.team1.portal.domain.document.dto;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import java.util.List;

public record DocumentPageQuery(
        @Schema(description = "0부터 시작하는 페이지", defaultValue = "0")
        @Min(0)
        Integer page, // 0부터 시작, 기본 0

        @Schema(description = "페이지 크기", defaultValue = "20")
        @Min(1)
        @Max(100)
        Integer size // 페이지 크기, 기본 20
) {
    // 생략한 페이지 조건에 기본값을 적용한다.
    public DocumentPageQuery {
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
    }

    // 오버플로와 과도한 조회 범위를 DB 호출 전에 거부한다.
    public void validate() {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(
                    new ErrorResponse.FieldError("page", "조회 가능한 페이지 범위를 확인해 주세요.")
            ));
        }
    }
}

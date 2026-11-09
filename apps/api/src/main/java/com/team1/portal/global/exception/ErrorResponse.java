package com.team1.portal.global.exception;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record ErrorResponse(
        @Schema(description = "오류 코드", example = "VALIDATION_ERROR")
        String code, // 오류 코드
        @Schema(description = "오류 안내 문구", example = "입력값을 확인해 주세요.")
        String message, // 오류 안내 문구
        @Schema(description = "입력 필드별 오류 (없으면 빈 목록 전달)")
        List<FieldError> fieldErrors // 입력 필드별 오류 (없으면 빈 목록 전달)
) {
    public ErrorResponse {
        fieldErrors = List.copyOf(fieldErrors);
    }

    // 필드 오류가 없는 경우
    public static ErrorResponse of(String code, String message) { // 빈 목록을 매번 직접 전달하지 않도록 만든 정적 생성 메서드
        return new ErrorResponse(code, message, List.of());
    }

    // 입력 필드 하나에 대한 오류 정보
    public record FieldError(
            @Schema(description = "오류가 난 필드 이름", example = "title")
            String field, // 오류가 난 필드 이름
            @Schema(description = "해당 필드의 안내 문구", example = "입력값을 확인해 주세요.")
            String message // 해당 필드의 안내 문구
    ) {
    }
}

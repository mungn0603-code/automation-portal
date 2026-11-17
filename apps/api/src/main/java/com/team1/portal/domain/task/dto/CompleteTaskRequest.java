package com.team1.portal.domain.task.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CompleteTaskRequest(
        @NotNull
        @PositiveOrZero
        @Schema(description = "마지막으로 조회한 할 일 version", example = "0")
        Long version, // 최초 요청의 할 일 버전. 동일 요청 재전송에도 원래 값 유지

        @NotNull
        @Schema(description = "요청별 UUID. 동일 요청 재전송에는 같은 값 사용")
        UUID requestId, // 사용자·대상·요청 내용이 같은 경우만 재전송 허용

        @Size(max = 500)
        @Schema(description = "완료 메모. 앞뒤 공백 제거 후 최대 500자, 빈 문자열은 null")
        String memo // 선택 완료 메모
) {
    // 비교·저장 전에 메모 공백과 빈 문자열 정규화
    public CompleteTaskRequest {
        memo = memo == null || memo.isBlank() ? null : memo.strip();
    }
}

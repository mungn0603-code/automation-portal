package com.team1.portal.domain.task.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CreateTaskMemoRequest(
        @NotNull
        @Schema(description = "메모 요청별 UUID. 재전송 시 같은 값 사용")
        UUID requestId, // 동일 요청의 중복 저장 방지

        @NotBlank
        @Size(max = 2000)
        @Schema(description = "앞뒤 공백 제거 후 1~2000자")
        String content // 누적할 메모 내용
) {
    // 저장과 중복 비교 전에 입력 내용을 정규화
    public CreateTaskMemoRequest {
        content = content == null ? null : content.strip();
    }
}

package com.team1.portal.domain.task.dto;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

import java.util.List;
import java.util.UUID;

public record CancelTaskRequest(
        @NotNull
        @PositiveOrZero
        @Schema(description = "마지막으로 조회한 할 일 version")
        Long version, // 최초 요청 버전, 재전송 때도 유지

        @NotNull
        @Schema(description = "요청별 UUID. 동일 요청 재전송에는 같은 값 사용")
        UUID requestId, // 완료 취소와 확인 취소 사이에도 재사용 불가

        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "취소할 현재 유효 완료 또는 확인 이력 ID")
        String targetActionLogId, // 문자열 양의 Long ID

        @Size(max = 500)
        @Schema(description = "취소 메모. 앞뒤 공백 제거 후 최대 500자")
        String memo // 생략·빈 문자열은 null
) {
    // 중복 요청 비교 전에 메모를 정규화
    public CancelTaskRequest {
        memo = memo == null || memo.isBlank() ? null : memo.strip();
    }

    // 대상 ID의 숫자 형식과 Long 범위를 확인
    public long targetId() {
        try {
            if (targetActionLogId == null || !targetActionLogId.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(targetActionLogId);
        } catch (NumberFormatException exception) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(
                    new ErrorResponse.FieldError("targetActionLogId", "양의 정수 ID를 입력해 주세요.")));
        }
    }
}

package com.team1.portal.domain.task.dto;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

public record BulkReviewTaskRequest(
        @NotEmpty
        @Size(max = 100)
        List<@NotNull @Valid Item> items // 확인할 업무 1~100건, 응답도 요청 순서 유지
) {
    // 같은 업무나 요청 UUID가 중복된 묶음은 저장 전에 거부한다.
    public void validateItems() {
        var ids = new HashSet<String>();
        var requests = new HashSet<UUID>();
        for (var item : items) {
            if (!ids.add(item.taskId()) || !requests.add(item.requestId())) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR);
            }
        }
    }

    public record Item(
            @NotBlank
            @Pattern(regexp = "[1-9][0-9]*")
            String taskId, // 확인할 업무 ID

            @NotNull
            @PositiveOrZero
            Long version, // 최초 조회 버전, 재전송에도 원래 값 유지

            @NotNull
            UUID requestId, // 업무마다 다른 UUID, 재전송 시 같은 값 유지

            @Size(max = 2000)
            @Schema(description = "선택 확인 메모, 앞뒤 공백 제거 후 최대 2000자")
            String memo // 업무별 확인 메모, 빈 문자열은 null
    ) {
        // 개별 확인과 같은 메모 정규화를 적용한다.
        public Item {
            memo = memo == null || memo.isBlank() ? null : memo.strip();
        }

        // 개별 확인의 버전·재전송·메모 계약을 그대로 사용한다.
        public ReviewTaskRequest reviewRequest() {
            return new ReviewTaskRequest(version, requestId, memo);
        }
    }
}

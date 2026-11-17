package com.team1.portal.domain.document.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;

public record DocumentReplaceRequest(
        @Min(1)
        @Schema(description = "목록에서 조회한 현재 내용 판", example = "1")
        int contentRevision // 교체·복원 전 확인한 현재 내용 판
) {
}

package com.team1.portal.domain.course.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record CourseDeletionResponse(
        String courseId, // 삭제 또는 보관한 과정 ID

        @Schema(description = "처리 이력이 없으면 DELETED, 있으면 ARCHIVED")
        Disposition disposition // 실제 처리 결과
) {
    public enum Disposition {
        DELETED,
        ARCHIVED
    }
}

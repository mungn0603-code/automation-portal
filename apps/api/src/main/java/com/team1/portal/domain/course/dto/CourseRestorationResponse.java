package com.team1.portal.domain.course.dto;

import com.team1.portal.domain.task.service.TaskRecalculationService;

public record CourseRestorationResponse(
        CourseResponse.CourseInfo course, // 보관 해제 후 현재 버전·배정·읽기 전용 여부

        TaskRecalculationService.Result recalculation // 현재 규칙을 적용한 미완료 업무와 완료 보존 결과
) {
}

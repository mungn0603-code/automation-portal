package com.team1.portal.domain.task.dto;

import java.util.List;

public record BulkReviewTaskResponse(
        List<TaskResponse.TaskInfo> items // 요청 순서의 현재 업무, 동일 요청 재전송 결과 포함
) {
}

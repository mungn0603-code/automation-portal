package com.team1.portal.domain.home.dto;

import com.team1.portal.domain.task.dto.TaskResponse;

import java.time.LocalDate;
import java.util.List;

public record LeaderHomeResponse(
        LocalDate today, // 모든 집계에 사용한 KST 오늘

        int dueSoonBusinessDays, // 오늘 이후 임박 기준 영업일 수

        Summary summary, // 페이지와 무관한 전체 건수

        TaskResponse.TaskPage alerts, // 조회 가능한 기한 지남·임박 TODO

        TaskResponse.TaskPage pendingReviews // 실제 확인 권한이 있는 DONE 업무
) {
    public record Summary(
            long overdueCount, // 오늘 이전 마감 TODO

            long dueSoonCount, // 오늘부터 N영업일까지 마감 TODO

            long pendingReviewCount, // 실제 확인 가능한 전체 대기 수

            List<AreaOverdue> overdueByArea // 기한 지난 업무가 있는 조회 가능 영역
    ) {
        // 영역별 집계 목록을 불변 복사한다.
        public Summary {
            overdueByArea = List.copyOf(overdueByArea);
        }
    }

    public record AreaOverdue(
            String areaId, // 조회 가능한 영역 ID

            String areaName, // 현재 영역 이름

            long count // 기한 지난 TODO 수, 공동 담당자 수와 무관
    ) {
    }
}

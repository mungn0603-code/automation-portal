package com.team1.portal.domain.integration.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record CourseSummaryResponse(
        String externalKey, // 과정 외부 키

        long total, // 대체되지 않은 마감형 업무 수

        long done, // 완료 또는 확인된 업무 수

        long overdue, // 마감일이 지난 미완료 업무 수

        long dueSoon, // 오늘부터 임박 기준일까지인 미완료 업무 수

        long awaitingReview, // 완료됐고 확인이 필요한 업무 수

        NextDue nextDue, // 다음 미완료 업무의 마감 정보, 없으면 null

        Instant lastActivityAt // 가장 최근 처리 시각, 없으면 null
) {
    public record NextDue(
            String title, // 업무 제목

            LocalDate dueDate, // 적용 마감일

            LocalDate rawDate, // 조정 전 마감일

            String shiftReason // 마감 조정 사유, 없으면 null
    ) {
    }

    public record Page(
            List<CourseSummaryResponse> items, // 현재 페이지의 과정 요약

            int page, // 0부터 시작하는 페이지 번호

            int size, // 요청한 페이지 크기

            long totalElements, // 필터에 맞는 전체 과정 수

            long totalPages // 필터에 맞는 전체 페이지 수
    ) {
    }
}

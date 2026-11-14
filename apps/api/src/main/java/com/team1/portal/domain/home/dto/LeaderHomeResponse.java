package com.team1.portal.domain.home.dto;

import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.course.dto.CourseResponse;

import java.time.LocalDate;
import java.util.List;

public record LeaderHomeResponse(
        LocalDate today, // 모든 집계에 사용한 KST 오늘

        int dueSoonBusinessDays, // 오늘 이후 임박 기준 영업일 수

        Summary summary, // 페이지와 무관한 전체 건수

        TaskResponse.TaskPage alerts, // 조회 가능한 기한 지남·임박 TODO

        TaskResponse.TaskPage pendingReviews, // 실제 확인 권한이 있는 DONE 업무

        long activeCourseCount, // 조회 가능 과정 중 시작일~종료일에 오늘을 포함하는 수

        CoursePage courses, // 조회 가능한 과정과 영역별 진행률

        RecordPage records // 현재 유효한 완료 이력의 최신순 페이지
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

    public record CoursePage(
            List<HomeCourse> items, // 현재 페이지의 과정

            int page, // 0부터 시작하는 페이지

            int size, // 페이지 크기

            long totalElements, // 과정 필터 적용 후 전체 과정 수

            int totalPages // 전체 페이지 수
    ) {
        // 과정 목록을 불변 복사한다.
        public CoursePage {
            items = List.copyOf(items);
        }
    }

    public record HomeCourse(
            CourseResponse.CourseInfo course, // 조회 가능한 영역의 공동 담당 배정만 포함

            boolean orgUnitClosed, // 현재 조직의 폐쇄 여부

            List<AreaProgress> areas, // 조회 가능한 영역만, 미배정·업무 없음도 0/0

            long overdueCount, // 조회 가능 영역의 기한 지난 TODO 수

            TaskResponse.TaskInfo nextTask // 오늘 이후 마감 TODO 중 가장 빠른 업무, 없으면 null
    ) {
        // 영역 진행률 목록을 불변 복사한다.
        public HomeCourse {
            areas = List.copyOf(areas);
        }
    }

    public record AreaProgress(
            String areaId, // 조회 가능한 영역 ID

            String areaName, // 현재 영역 이름

            boolean canReview, // 사용자별 리더 확인 범위, 업무 상태와 별도

            long completedCount, // DONE·REVIEWED 업무 수

            long totalCount // TODO·DONE·REVIEWED 업무 수
    ) {
    }

    public record RecordPage(
            List<CompletionRecord> items, // 현재 유효한 완료 처리 기록

            int page, // 0부터 시작하는 페이지

            int size, // 페이지 크기

            long totalElements, // 조회 가능한 현재 완료 기록 수

            int totalPages // 전체 페이지 수
    ) {
        // 처리 기록 목록을 불변 복사한다.
        public RecordPage {
            items = List.copyOf(items);
        }
    }

    public record CompletionRecord(
            TaskResponse.TaskInfo task, // 현재 업무·공동 담당자·실제 완료/확인자·버전

            String orgUnitId, // 과정의 현재 조직 ID

            String orgUnitName, // 과정의 현재 조직 이름

            boolean orgUnitClosed, // 현재 조직의 폐쇄 여부

            boolean canReview, // 현재 DONE·확인 필요·리더 처리 범위를 모두 충족하는지

            String completionMemo // 현재 유효한 완료 이력의 메모, 없으면 null
    ) {
    }

}

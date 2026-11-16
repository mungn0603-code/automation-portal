package com.team1.portal.domain.home.dto;

import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.task.dto.TaskResponse;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

public record AssigneeHomeResponse(
        LocalDate today, // 모든 날짜 판정에 사용한 KST 오늘

        int dueSoonBusinessDays, // 오늘 다음부터 세는 임박 영업일 수

        Summary summary, // 페이지와 무관한 내 배정 TODO 전체 건수

        TaskResponse.TaskPage alerts, // 기한 지남·오늘·임박인 내 배정 업무

        List<CalendarDay> calendar, // 요청 월의 TODO가 있는 날짜만 반환

        DayTasks dayTasks, // 선택일 TODO의 내 영역·다른 영역 건수

        CoursePage courses // 선택 범위의 과정 진행률·다음 내 업무
) {
    @Schema(name = "AssigneeHomeSummary")
    public record Summary(
            long todayCount, // 오늘 마감인 내 TODO

            long overdueCount, // 오늘 이전 마감인 내 TODO

            long dueSoonCount // 오늘부터 임박 기준까지인 내 TODO, todayCount 포함
    ) {
    }

    public record CalendarDay(
            LocalDate date, // TODO 최종 마감일

            long incompleteCount, // 선택 범위의 미완료 수

            long overdueCount // 오늘 이전이면 미완료 수, 그 외 0
    ) {
    }

    public record DayTasks(
            long mineCount, // 선택일 내 배정 영역의 TODO

            long otherCount // all에서만 반환하는 다른 영역 TODO
    ) {
    }

    @Schema(name = "AssigneeHomeCourse")
    public record HomeCourse(
            CourseResponse.CourseInfo course, // 과정 기본 정보, isReadOnly는 과정 정보 수정 제한

            long completedCount, // 선택 범위의 DONE·REVIEWED 수

            long totalCount, // 선택 범위의 전체 업무 수, ALWAYS 제외

            TaskResponse.TaskInfo nextTask // 내 TODO 중 가장 이른 마감·ID, 없으면 null
    ) {
    }

    @Schema(name = "AssigneeHomeCoursePage")
    public record CoursePage(
            List<HomeCourse> items, // 현재 페이지의 과정

            int page, // 0부터 시작하는 페이지

            int size, // 페이지 크기

            long totalElements, // 과정 필터 적용 후 전체 과정 수

            int totalPages // 전체 페이지 수
    ) {
    }
}

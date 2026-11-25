package com.team1.portal.domain.course.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.user.entity.UserRoleType;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record CourseScheduleResponse(
        CourseInfo course, // 일정 수정에 필요한 최소 과정 정보
        Permissions permissions // 현재 역할·범위·날짜로 계산한 변경 권한
) {
    public enum Source {
        SCHEDULE_UPDATE,
        END_DATE_CORRECTION,
        CSV_IMPORT
    }

    @Schema(name = "CourseScheduleCourseInfo")
    public record CourseInfo(
            String id, // 과정 ID
            String name, // 과정명
            String businessId, // 사업 ID
            String orgUnitId, // 담당 조직 ID

            @JsonFormat(shape = JsonFormat.Shape.STRING)
            LocalDate startDate, // 현재 시작일

            @JsonFormat(shape = JsonFormat.Shape.STRING)
            LocalDate endDate, // 현재 종료일

            long version, // 현재 과정 버전
            boolean isReadOnly // 보관 또는 종료일 경과 여부, 관리자 정정 권한과 별개
    ) {
    }

    @Schema(name = "CourseSchedulePermissions")
    public record Permissions(
            boolean canEditSchedule, // 종료일 당일까지 일반 일정 수정 가능
            boolean canCorrectEndDate // 종료 과정의 관리자 종료일 정정 가능
    ) {
    }

    @Schema(name = "CourseScheduleUpdated")
    public record Updated(
            CourseInfo course, // 저장 후 과정 일정·버전
            Permissions permissions, // 저장 후 날짜 기준 권한
            TaskRecalculationService.Result recalculation // 이번 요청의 실제 업무 처리 건수
    ) {
    }

    public record Dates(
            @JsonFormat(shape = JsonFormat.Shape.STRING)
            LocalDate startDate, // 변경 시점 시작일

            @JsonFormat(shape = JsonFormat.Shape.STRING)
            LocalDate endDate // 변경 시점 종료일
    ) {
    }

    public record ChangeData(
            Dates dates, // 변경 후 일정
            UserRoleType actorRole, // 처리 당시 역할
            String reason, // 관리자 정정 사유, 일반 변경은 null
            String importJobId, // CSV 변경일 때 작업 ID, 그 외 null
            TaskRecalculationService.Result recalculation // 실제 처리 결과
    ) {
    }

    @Schema(name = "CourseScheduleActor")
    public record Actor(
            String id, // 실제 처리자 ID
            String name, // 현재 이름
            UserRoleType role // 처리 당시 역할
    ) {
    }

    @Schema(name = "CourseScheduleChange")
    public record Change(
            String id, // 감사 기록 ID
            Source source, // 일정 수정·관리자 정정·CSV 변경
            String importJobId, // CSV 작업 ID, 그 외 null
            Dates before, // 변경 전 일정
            Dates after, // 변경 후 일정
            Actor actor, // 실제 처리자와 당시 역할
            String reason, // 필수 정정 사유 또는 null
            Instant createdAt // 변경 시각
    ) {
    }

    public record ChangePage(
            List<Change> items, // 시각·ID 내림차순 일정 변경 이력
            int page, // 0부터 시작하는 페이지
            int size, // 페이지 크기
            long totalElements, // 전체 이력 수
            int totalPages // 전체 페이지 수
    ) {
    }
}

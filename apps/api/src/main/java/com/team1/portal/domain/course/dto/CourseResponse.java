package com.team1.portal.domain.course.dto;

import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.LengthType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

public record CourseResponse(
        CourseInfo course // 상세 조회한 과정
) {
    public record CourseInfo(
            @Schema(description = "과정 ID")
            String id, // 과정 ID

            @Schema(description = "소속 사업 ID")
            String businessId, // 소속 사업 ID

            @Schema(description = "시스템 전체 고유 외부 키")
            String externalKey, // 시스템 전체 고유 외부 키

            @Schema(description = "담당 조직 ID")
            String orgUnitId, // 담당 조직 ID

            @Schema(description = "과정 이름")
            String name, // 과정 이름

            @Schema(description = "과정 시작일")
            LocalDate startDate, // 과정 시작일

            @Schema(description = "과정 종료일")
            LocalDate endDate, // 과정 종료일

            @Schema(description = "정원, null이면 미지정")
            Integer capacity, // 정원, null이면 미지정

            @Schema(description = "양끝 포함 180일 이상 LONG, 미만 SHORT")
            LengthType lengthType, // 양끝 포함 180일 이상 LONG, 미만 SHORT

            @Schema(description = "일정 개정 번호, 최초 1")
            int scheduleRevision, // 일정 개정 번호, 최초 1

            @Schema(description = "동시 변경 검사용 과정 버전")
            long version, // 동시 변경 검사용 과정 버전

            @Schema(description = "영역별 공동 담당 배정, 미배정 영역은 생략 가능")
            List<CourseAssignees> assignees // 영역별 공동 담당 배정, 미배정 영역은 생략 가능
    ) {
        // 응답 배정 목록을 불변으로 보존
        public CourseInfo {
            assignees = List.copyOf(assignees);
        }

        // 트랜잭션 안에서 과정과 별도 조회한 배정을 응답으로 변환
        public static CourseInfo from(
                Course course, // 조회한 과정
                List<CourseAssignees> assignees // 영역별로 묶은 현재 배정
        ) {
            return new CourseInfo(
                    course.getId().toString(),
                    course.getBusiness().getId().toString(),
                    course.getExternalKey(),
                    course.getOrgUnit().getId().toString(),
                    course.getName(),
                    course.getStartDate(),
                    course.getEndDate(),
                    course.getCapacity(),
                    course.getLengthType(),
                    course.getScheduleRevision(),
                    course.getVersion(),
                    assignees
            );
        }
    }

    public record Created(
            CourseInfo course, // 새로 저장한 과정과 현재 배정
            @Schema(description = "같은 트랜잭션에서 실제 저장한 할 일 수", example = "4")
            int generatedTaskCount // 템플릿 수가 아닌 실제 생성 건수
    ) {
    }

    public record CoursePage(
            List<CourseInfo> items, // 현재 페이지의 과정
            int page, // 0부터 시작하는 페이지 번호
            int size, // 페이지당 최대 항목 수
            long totalElements, // 조건에 맞는 전체 과정 수
            int totalPages // 전체 페이지 수
    ) {
        // 응답 과정 목록을 불변으로 보존
        public CoursePage {
            items = List.copyOf(items);
        }
    }
}

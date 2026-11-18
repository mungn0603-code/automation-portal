package com.team1.portal.domain.course.dto;

import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.user.entity.UserStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.time.Instant;
import java.util.List;
import java.util.Collection;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.Map;

public record CourseResponse(
        CourseInfo course // 상세 조회한 과정
) {
    // 미배정 영역은 생략하고 영역명·현재 담당자 이름·이메일·상태를 ID 순으로 반환
    public static List<CourseResponse.AreaAssignees> groupedAssignments(Collection<CourseAssignee> assignments) {
        Map<Long, List<CourseAssignee>> grouped = new java.util.TreeMap<>();
        for (var assignment : assignments) {
            grouped.computeIfAbsent(assignment.getArea().getId(), key -> new ArrayList<>())
                    .add(assignment);
        }
        return grouped.entrySet().stream().map(entry -> {
            var ordered = entry.getValue().stream()
                    .sorted(Comparator.comparing(value -> value.getUser().getId()))
                    .toList();
            return new CourseResponse.AreaAssignees(
                    entry.getKey().toString(),
                    ordered.getFirst().getArea().getName(),
                    ordered.stream().map(value -> value.getUser().getId().toString()).toList(),
                    ordered.stream().map(value -> new CourseResponse.AssigneeInfo(
                            value.getUser().getId().toString(),
                            value.getUser().getName(),
                            value.getUser().getEmail(),
                            value.getUser().getStatus()
                    )).toList()
            );
        }).toList();
    }

    @Schema(name = "CourseDetailInfo")
    public record CourseInfo(
            @Schema(description = "과정 ID")
            String id, // 과정 ID

            @Schema(description = "소속 사업 ID")
            String businessId, // 소속 사업 ID

            @Schema(description = "시스템 전체 고유 외부 키")
            String externalKey, // 시스템 전체 고유 외부 키

            @Schema(description = "담당 조직 ID")
            String orgUnitId, // 담당 조직 ID

            @Schema(description = "현재 담당 조직 이름. 비활성·폐쇄 조직도 포함")
            String orgUnitName, // 현재 조직 표시 이름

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

            @Schema(description = "보관 시각. 미보관이면 null")
            Instant archivedAt, // 처리 이력이 있는 과정을 보관한 시각

            @Schema(description = "과정 정보 수정 제한. KST 오늘이 종료일보다 늦거나 보관된 경우 true, 할 일 처리와 별도")
            boolean isReadOnly, // 종료일 당일까지는 날짜 경과만으로 읽기 전용이 되지 않음

            @Schema(description = "현재 영역명·담당자 이름·이메일·상태를 포함한 공동 담당 배정, 미배정 영역은 생략 가능")
            List<AreaAssignees> assignees // 영역별 공동 담당 배정, 미배정 영역은 생략 가능
    ) {
        // 응답 배정 목록을 불변으로 보존
        public CourseInfo {
            assignees = List.copyOf(assignees);
        }

        // 트랜잭션 안에서 과정과 별도 조회한 배정을 응답으로 변환
        public static CourseInfo from(
                Course course, // 조회한 과정
                List<AreaAssignees> assignees, // 영역별로 묶은 현재 배정
                LocalDate today // 서비스에서 한 번 계산한 KST 오늘 날짜
        ) {
            return new CourseInfo(
                    course.getId().toString(),
                    course.getBusiness().getId().toString(),
                    course.getExternalKey(),
                    course.getOrgUnit().getId().toString(),
                    course.getOrgUnit().getName(),
                    course.getName(),
                    course.getStartDate(),
                    course.getEndDate(),
                    course.getCapacity(),
                    course.getLengthType(),
                    course.getScheduleRevision(),
                    course.getVersion(),
                    course.getDeletedAt(),
                    course.getDeletedAt() != null || today.isAfter(course.getEndDate()),
                    assignees
            );
        }
    }

    public record AreaAssignees(
            @Schema(description = "담당 영역 ID", example = "1")
            String areaId, // 공동 담당할 업무 영역

            @Schema(description = "현재 담당 영역 이름. 과거 이력에 저장되지 않은 경우 null")
            String areaName, // 현재 표시 이름 또는 감사에 저장된 당시 이름

            @Schema(description = "담당자 ID 오름차순 목록")
            List<String> userIds, // 배정 저장 요청에 사용하는 사용자 ID

            @Schema(description = "userIds와 같은 순서의 현재 담당자 정보. 비활성 사용자도 포함")
            List<AssigneeInfo> users // 기존 배정을 표시할 이름·이메일·상태
    ) {
        // 응답의 담당자 ID와 표시 정보를 불변 복사
        public AreaAssignees {
            userIds = List.copyOf(userIds);
            users = List.copyOf(users);
        }
    }

    @Schema(name = "CourseAssigneeInfo")
    public record AssigneeInfo(
            @Schema(description = "담당자 ID", example = "3")
            String id, // 현재 배정된 사용자

            @Schema(description = "현재 사용자 이름", example = "담당자 A")
            String name, // 과거 처리자 기록과 구분되는 현재 이름

            @Schema(description = "현재 담당자 이메일. 비활성 담당자도 포함하며 과거 이력에 저장되지 않은 경우 null")
            String email, // 현재 이메일 또는 감사에 저장된 당시 이메일

            @Schema(description = "현재 계정 상태. INACTIVE는 비활성 표시", example = "ACTIVE")
            UserStatus status // ACTIVE / INACTIVE / PENDING
    ) {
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

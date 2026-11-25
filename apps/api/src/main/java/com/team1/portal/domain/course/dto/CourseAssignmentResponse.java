package com.team1.portal.domain.course.dto;

import java.util.List;
import io.swagger.v3.oas.annotations.media.Schema;

public record CourseAssignmentResponse(
        CourseInfo course, // 배정 변경용 최소 과정과 현재 배정
        Permissions permissions // 현재 역할·배정·날짜로 계산한 변경 범위
) {
    @Schema(name = "CourseAssignmentInfo")
    public record CourseInfo(
            String id, // 과정 ID

            String businessId, // 사업 ID

            String orgUnitId, // 담당 조직 ID

            @Schema(description = "현재 담당 조직 이름. 비활성·폐쇄 조직도 포함")
            String orgUnitName, // 현재 조직 표시 이름

            long version, // 업무 버전과 구분하는 과정 버전

            boolean isReadOnly, // 보관 또는 종료일 경과 여부

            List<CourseResponse.AreaAssignees> assignees // 사용자 ID 순 현재 배정, 비활성 담당자 포함
    ) {
        // 응답 배정 목록을 불변으로 유지
        public CourseInfo {
            assignees = List.copyOf(assignees);
        }
    }

    @Schema(name = "CourseAssignmentPermissions")
    public record Permissions(
            boolean canReplaceAssignments, // 일반 변경 범위를 가진 활성 과정 관리자·비활성 배정 처리 리더
            boolean canReplaceEndedAssignments // 종료된 비보관 과정의 관리자 예외 범위
    ) {
    }
    @Schema(name = "CourseAssignmentUpdated")
    public record Updated(
            CourseInfo course, // 교체 후 과정 버전과 현재 배정
            Permissions permissions, // 교체 후 비활성 배정 상태 기준 권한
            AssignmentChange assignmentChange // 이번 요청에서 실제로 달라진 영역·업무 수
    ) {
    }

    public record AssignmentChange(
            int changedAreaCount, // 사용자 집합이 달라진 영역 수
            int assignmentChangedTaskCount // 해당 영역의 기존 비대체 TODO 수, 공동 담당자 수와 무관
    ) {
    }

}

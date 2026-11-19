package com.team1.portal.domain.task.dto;

import com.team1.portal.domain.task.entity.TaskIssue;
import io.swagger.v3.oas.annotations.media.Schema;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;

public record TaskIssueResponse(
        Info issue, // 저장된 불일치와 현재 업무·과정 식별 정보

        JsonNode details // 발견 당시 before·expected 스냅샷, 현재 규칙으로 재계산하지 않음
) {
    @Schema(name = "TaskIssueInfo")
    public record Info(
            String id, // 불일치 기록 ID

            String taskId, // 완료 스냅샷을 보존한 업무 ID

            String businessId, // 현재 과정의 사업 ID

            String courseId, // 현재 과정 ID

            String courseName, // 현재 과정 이름

            String areaId, // 현재 저장 업무의 영역 ID

            String title, // 현재 업무 스냅샷 제목, 발견 당시 값은 details.before

            TaskIssue.Type issueType, // 일정 또는 템플릿 변경에 따른 불일치

            int detectedScheduleRevision, // 발견 당시 일정 개정

            int detectedTemplateRevision, // 발견 당시 템플릿 개정

            Instant createdAt, // 불일치 발견 시각

            Instant resolvedAt, // 해결 시각, 미해결이면 null

            String resolvedBy, // 해결 사용자 ID, 미해결이면 null

            String resolutionNote // 해결 메모, 없으면 null
    ) {
        // 현재 식별 정보와 변경하지 않은 발견·해결 메타데이터를 응답에 담는다.
        public static Info from(TaskIssue issue) {
            var task = issue.getTask();
            var course = task.getCourse();
            return new Info(issue.getId().toString(), task.getId().toString(), course.getBusiness().getId().toString(),
                    course.getId().toString(), course.getName(), task.getArea().getId().toString(), task.getTitleSnapshot(),
                    issue.getIssueType(), issue.getDetectedScheduleRevision(), issue.getDetectedTemplateRevision(),
                    issue.getCreatedAt(), issue.getResolvedAt(),
                    issue.getResolvedBy() == null ? null : issue.getResolvedBy().toString(), issue.getResolutionNote());
        }
    }

    @Schema(name = "TaskIssuePage")
    public record Page(
            List<Info> items, // 발견 시각·ID 내림차순 불일치

            int page, // 0부터 시작하는 현재 페이지

            int size, // 요청 페이지 크기

            long totalElements, // 필터 적용 후 전체 불일치 수

            int totalPages // 필터 적용 후 전체 페이지 수
    ) {
        // 응답 생성 이후 항목 변경을 막는다.
        public Page {
            items = List.copyOf(items);
        }
    }
}

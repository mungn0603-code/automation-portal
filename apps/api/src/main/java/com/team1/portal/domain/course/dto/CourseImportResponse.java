package com.team1.portal.domain.course.dto;

import com.team1.portal.domain.course.entity.CourseImportJob;
import com.team1.portal.domain.course.entity.CourseImportRow;
import com.team1.portal.domain.course.service.CourseImportPreviewService;
import com.team1.portal.domain.course.service.CourseImportRowValidator;
import tools.jackson.databind.JsonNode;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

public record CourseImportResponse(
        Job job // 저장된 가져오기 작업
) {
    public record Job(
            String id, // 가져오기 작업 ID
            String kind, // 현재 COURSES
            CourseImportJob.Status status, // 미리보기·적용·취소 상태
            long version, // 작업 변경 충돌 확인용 버전
            String businessId, // 대상 사업 ID
            String fileName, // 경로를 제거한 표시용 파일명
            Actor createdBy, // 업로드 관리자
            Instant createdAt, // 서버 생성 시각
            Summary summary, // 미리보기 시점 건수
            boolean canApply, // PREVIEW이고 행 오류가 없는지 여부, 적용 직전 재검사는 별도
            List<String> requiredWarningKeys, // 적용 전 확인할 경고 키
            Instant appliedAt, // 적용 전에는 null
            Actor appliedBy, // 적용 전에는 null
            JsonNode result // 실제 적용 결과, 적용 전에는 null
    ) {
    }

    @Schema(name = "CourseImportActor")
    public record Actor(
            String id, // 관리자 ID
            String name // 현재 관리자 이름
    ) {
    }

    public record Summary(
            int totalRowCount, // CSV 데이터 행 수
            int addedCount, // 신규 과정 행 수
            int changedCount, // 기존 과정 변경 행 수
            int unchangedCount, // 기존 값과 같은 행 수
            int errorRowCount, // 하나 이상 오류가 있는 행 수
            int warningRowCount, // 판정과 별도로 하나 이상 경고가 있는 행 수
            int missingCourseCount // 같은 사업에서 파일에 없는 미보관 과정 수
    ) {
    }

    @Schema(name = "CourseImportRow")
    public record Row(
            int rowNumber, // 헤더를 1로 하는 CSV 레코드 번호
            String externalKey, // 정규화한 입력 외부 키
            CourseImportRow.Disposition disposition, // 추가·변경·변경 없음·오류
            String courseId, // 같은 사업의 기존 과정, 신규·미해결은 null
            Long courseVersion, // 미리보기 당시 과정 버전, 신규·미해결은 null
            List<CourseImportPreviewService.Change> changes, // 실제 변경 전후 값
            List<CourseImportRowValidator.Issue> errors, // 행별 오류
            List<CourseImportPreviewService.Warning> warnings // 확인이 필요한 경고
    ) {
        // 내부 적용 입력과 참조 ID 목록을 제외하고 공개 행 결과만 구성
        public static Row from(CourseImportPreviewService.RowPreview row) {
            return new Row(row.rowNumber(), row.externalKey(), row.disposition(),
                    row.courseId() == null ? null : row.courseId().toString(), row.courseVersion(),
                    row.changes(), row.errors(), row.warnings());
        }
    }

    @Schema(name = "CourseImportMissingCourse")
    public record MissingCourse(
            String id, // 파일에 없는 같은 사업의 과정 ID
            String externalKey, // 과정 외부 키
            String name // 과정 이름
    ) {
    }

    public record RowPage(
            List<Row> items, // 원래 행 번호 순 결과
            int page, // 0부터 시작하는 페이지
            int size, // 페이지 크기
            long totalElements, // 전체 행 수
            int totalPages // 전체 페이지 수
    ) {
    }

    public record MissingCoursePage(
            List<MissingCourse> items, // 미리보기 당시 ID 순 누락 과정
            int page, // 0부터 시작하는 페이지
            int size, // 페이지 크기
            long totalElements, // 누락 과정 전체 수
            int totalPages // 전체 페이지 수
    ) {
    }
}

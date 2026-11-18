package com.team1.portal.domain.course.dto;

import com.team1.portal.domain.user.entity.UserRoleType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

public record CourseHistoryResponse(
        Actor lastModifiedBy, // 최신 변경 처리자, 조회 가능한 이력이 없거나 시스템 변경이면 null

        Instant lastModifiedAt, // 최신 변경 시각, 조회 가능한 이력이 없으면 null

        List<Change> items, // 변경 시각·이력 ID 내림차순

        int page, // 0부터 시작하는 페이지

        int size, // 페이지당 최대 항목 수

        long totalElements, // 해당 과정의 전체 변경 이력 수

        int totalPages // 전체 페이지 수
) {
    // 응답 생성 뒤 변경 이력 목록을 수정할 수 없도록 복사한다.
    public CourseHistoryResponse {
        items = List.copyOf(items);
    }

    @Schema(name = "CourseHistorySource")
    public enum Source {
        COURSE_ARCHIVE,
        COURSE_RESTORE,
        COURSE_UPDATE,
        COURSE_ASSIGNMENTS_UPDATE,
        COURSE_ENDED_ASSIGNMENTS_UPDATE,
        SCHEDULE_UPDATE,
        END_DATE_CORRECTION,
        CSV_IMPORT
    }

    @Schema(name = "CourseHistoryActor")
    public record Actor(
            String id, // 실제 처리자 ID

            String name, // 처리자의 현재 이름

            UserRoleType role // 변경 당시 역할, 저장된 역할이 없으면 null
    ) {
    }

    @Schema(name = "CourseHistoryFieldChange")
    public record FieldChange(
            String field, // name·capacity·orgUnitId·startDate·endDate·assignees·archivedAt 중 변경된 필드

            @Schema(description = "변경 전 값. 필드에 따라 문자열·정수·배정 목록 또는 null")
            Object before, // 변경 전 저장값, 정원 미지정은 null

            @Schema(description = "변경 후 값. 필드에 따라 문자열·정수·배정 목록 또는 null")
            Object after // 변경 후 저장값, 배정은 영역별 담당자 목록
    ) {
    }

    @Schema(name = "CourseHistoryChange")
    public record Change(
            String id, // 원본 감사 기록 ID

            Source source, // 정보·배정·일정·CSV·보관·복원 변경 종류

            String importJobId, // CSV 적용 작업 ID, 그 외 null

            List<FieldChange> changes, // 실제 달라진 공개 필드의 변경 전후 값

            Actor actor, // 실제 처리자와 당시 역할, 시스템 변경이면 null

            String reason, // 관리자 예외 정정·종료 배정 교체 사유, 일반 변경은 null

            Instant createdAt // 변경 당시 시각
    ) {
        // 필드별 변경 목록을 불변으로 보존한다.
        public Change {
            changes = List.copyOf(changes);
        }
    }
}

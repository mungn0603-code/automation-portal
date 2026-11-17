package com.team1.portal.domain.task.dto;

import com.team1.portal.domain.calendar.service.ShiftDetail;
import com.team1.portal.domain.calendar.service.ShiftReason;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.user.entity.UserStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

public record TaskResponse(
        TaskInfo task // 상세 조회한 할 일
) {
    public record TaskInfo(
            @Schema(description = "할 일 ID")
            String id, // 할 일 ID

            @Schema(description = "사업 ID")
            String businessId, // 사업 ID

            @Schema(description = "과정 ID")
            String courseId, // 과정 ID

            @Schema(description = "현재 과정 이름")
            String courseName, // 현재 과정 이름

            @Schema(description = "과정의 현재 조직 ID")
            String orgUnitId, // 현재 과정 조직

            @Schema(description = "과정의 현재 조직 이름")
            String orgUnitName, // 조직 표시 이름

            @Schema(description = "과정 조직의 폐쇄 여부")
            boolean orgUnitClosed, // 폐쇄 조직 표시용

            @Schema(description = "업무 영역 ID")
            String areaId, // 업무 영역 ID

            @Schema(description = "현재 영역 이름")
            String areaName, // 현재 영역 이름

            @Schema(description = "현재 과정·영역의 공동 담당자, 비활성 사용자도 포함")
            List<AssigneeInfo> assignees, // 현재 과정·영역의 공동 담당자, 비활성 사용자도 포함

            @Schema(description = "보관·대체에 따른 변경 제한. 과정 종료일·업무 마감일 경과와 무관, 사용자 권한과 별도")
            boolean isReadOnly, // 보관·대체에 따른 변경 제한. 과정 종료일·업무 마감일 경과와 무관, 사용자 권한과 별도

            @Schema(description = "대체된 원본이 연결하는 현재 업무 ID. 없으면 null")
            String supersededByTaskId, // 연결된 업무는 별도로 현재 조회 권한 검사

            @Schema(description = "생성 당시 업무 제목")
            String title, // 생성 당시 업무 제목

            @Schema(description = "생성 당시 업무 수행자 설명")
            String performer, // 생성 당시 업무 수행자 설명

            @Schema(description = "생성 당시 사용 시스템")
            String systemName, // 생성 당시 사용 시스템

            @Schema(description = "생성 당시 표기 문구")
            String displayText, // 생성 당시 표기 문구

            @Schema(description = "생성·반영 당시 태그 ID·이름. ID 오름차순")
            List<TagInfo> tags, // 생성·반영 당시 태그 ID·이름. ID 오름차순

            @Schema(description = "당시 연결 문서. 접근 불가 항목은 available=false")
            List<DocumentInfo> documents, // 당시 연결 문서. 접근 불가 항목은 available=false

            @Schema(description = "생성 당시 업무 단계")
            String phase, // 생성 당시 업무 단계

            @Schema(description = "생성 당시 기준일 유형")
            ReferenceType referenceType, // 생성 당시 기준일 유형

            @Schema(description = "생성 당시 리더 확인 필요 여부")
            boolean requiresReview, // 생성 당시 리더 확인 필요 여부

            @Schema(description = "현재 사용자의 관리자·리더 확인 범위 여부, 업무 상태와 별개")
            boolean canReviewInArea, // 조회만 가능한 영역 표시용, 완료 권한과 별개

            @Schema(description = "현재 상태·확인 필요 여부·사용자 범위로 확인 요청이 가능한지")
            boolean canReview, // 실제 확인 API는 저장 시 권한·상태·버전을 재검사

            @Schema(description = "월 주기는1부터, 단일·상시는0")
            int occurrenceNo, // 월 주기는1부터, 단일·상시는0

            @Schema(description = "월 주기 시작일, 다른 유형은null")
            LocalDate periodStart, // 월 주기 시작일, 다른 유형은null

            @Schema(description = "월 주기 종료일, 다른 유형은null")
            LocalDate periodEnd, // 월 주기 종료일, 다른 유형은null

            @Schema(description = "보정 전 마감, 상시는null")
            LocalDate rawDueDate, // 보정 전 마감, 상시는null

            @Schema(description = "최종 마감, 상시는null")
            LocalDate dueDate, // 최종 마감, 상시는null

            @Schema(description = "보존된 보정 사유, 기존 상세가 없으면null")
            Set<ShiftReason> shiftReasons, // 보존된 보정 사유, 기존 상세가 없으면null

            @Schema(description = "앞당긴 달력 일수, 상시·미보정은0")
            long shiftedDays, // 앞당긴 달력 일수, 상시·미보정은0

            @Schema(description = "보존된 날짜별 보정 사유, 기존 상세가 없으면null")
            List<ShiftDetail> shiftDetails, // 보존된 날짜별 보정 사유, 기존 상세가 없으면null

            @Schema(description = "TODO / DONE / REVIEWED")
            String status, // TODO / DONE / REVIEWED

            @Schema(description = "현재 사용자의 과정·영역 배정 여부, 처리권한과 별도")
            boolean isMyArea, // 현재 사용자의 과정·영역 배정 여부, 처리권한과 별도

            @Schema(description = "현재 유효한 실제 완료 처리자, 없으면null")
            ActorInfo completedBy, // 현재 유효한 실제 완료 처리자, 없으면null

            @Schema(description = "유효한 완료 시각, 없으면null")
            Instant completedAt, // 유효한 완료 시각, 없으면null

            @Schema(description = "현재 유효한 실제 확인 처리자, 없으면null")
            ActorInfo reviewedBy, // 현재 유효한 실제 확인 처리자, 없으면null

            @Schema(description = "유효한 확인 시각, 없으면null")
            Instant reviewedAt, // 유효한 확인 시각, 없으면null

            @Schema(description = "현재 유효한 완료 이력 ID, 없으면null")
            String completionActionLogId, // 현재 유효한 완료 이력 ID, 없으면null

            @Schema(description = "현재 유효한 확인 이력 ID, 없으면null")
            String reviewActionLogId, // 현재 유효한 확인 이력 ID, 없으면null

            @Schema(description = "동시 변경 검사용 업무 버전")
            long version // 동시 변경 검사용 업무 버전
    ) {
        // 응답 목록과 보정 집합을 불변 복사하고 보존값이 없는 null은 유지
        public TaskInfo {
            assignees = List.copyOf(assignees);
            tags = List.copyOf(tags);
            documents = List.copyOf(documents);
            shiftReasons = shiftReasons == null ? null : Set.copyOf(shiftReasons);
            shiftDetails = shiftDetails == null ? null : List.copyOf(shiftDetails);
        }
    }

    public record AssigneeInfo(
            String id, // 현재 담당자 ID
            String name, // 현재 담당자 이름
            UserStatus status // 현재 계정 상태, INACTIVE는 비활성 표시
    ) {
    }

    public record ActorInfo(
            String id, // 실제 처리 사용자 ID
            String name // 실제 처리 사용자의 현재 이름
    ) {
    }

    public record TagInfo(
            String id, // 연결 당시 태그 ID
            String name // 연결 당시 태그 이름
    ) {
    }

    public record DocumentInfo(
            String id, // 연결 문서 ID
            String title, // 현재 접근 가능한 문서 제목. 접근 불가이면 null
            boolean available // 현재 문서 접근 가능 여부
    ) {
    }

    public record TaskPage(
            List<TaskInfo> items, // 권한·필터에 맞는 현재 페이지
            int page, // 0부터 시작하는 페이지
            int size, // 페이지당 최대 항목 수
            long totalElements, // 권한·필터를 적용한 전체 건수
            int totalPages // 전체 페이지 수
    ) {
        // 조회 결과 목록을 불변 복사
        public TaskPage {
            items = List.copyOf(items);
        }
    }
}

package com.team1.portal.domain.course.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record CourseListFilter(
        @Schema(description = "과정명·외부 키 부분 검색. 생략·공백이면 전체")
        String q, // 앞뒤 공백을 제거해 검색할 단어

        @Schema(description = "조직 ID. 생략하면 전체이며 비활성·폐쇄 조직도 지정 가능")
        String orgUnitId, // 조직 필터, null이면 전체

        @Schema(description = "KST 오늘 기준 진행 상태. 생략하면 전체")
        ProgressStatus progressStatus, // 예정·진행 중·종료 상태

        @Schema(description = "미배정 영역 존재 여부. false도 필터 조건이며 생략하면 제한 없음")
        Boolean hasUnassignedArea, // 활성 템플릿의 활성 영역에 배정이 없는지

        @Schema(description = "INACTIVE 담당자 존재 여부. PENDING은 포함하지 않음")
        Boolean hasInactiveAssignee, // 현재 비활성 담당자가 있는지, null이면 제한 없음

        @Schema(description = "배정 확인 필요 여부. 미배정 영역 또는 비활성 담당자가 있는 과정")
        Boolean needsAssignmentReview // 체크박스는 true, 해제 시 생략해 전체 조회
) {
    @Schema(name = "CourseProgressStatus")
    public enum ProgressStatus {
        UPCOMING,
        ONGOING,
        ENDED
    }
}

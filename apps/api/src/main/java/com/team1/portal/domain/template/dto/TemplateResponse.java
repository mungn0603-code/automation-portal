package com.team1.portal.domain.template.dto;

import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record TemplateResponse(
        @Schema(description = "등록·상세 응답의 템플릿 정보")
        TemplateInfo template // 등록·상세 응답의 템플릿 정보
) {
    public record TemplateInfo(
            @Schema(description = "템플릿 ID")
            String id, // 템플릿 ID

            @Schema(description = "소속 사업 ID", example = "1")
            String businessId, // 소속 사업 ID

            @Schema(description = "사업 안에서 고유한 템플릿 키", example = "T1-TEST-001")
            String templateKey, // 사업 안에서 고유한 템플릿 키

            @Schema(description = "업무 영역 ID", example = "1")
            String areaId, // 업무 영역 ID

            @Schema(description = "생성할 할 일의 제목", example = "준비 서류 확인")
            String title, // 생성할 할 일의 제목

            @Schema(description = "업무 단계", example = "준비")
            String phase, // 업무 단계

            @Schema(description = "날짜 계산 기준 또는 상시 구분", example = "COURSE_START")
            ReferenceType referenceType, // 날짜 계산 기준 또는 상시 구분

            @Schema(description = "기본 달력일 오프셋", example = "-7")
            Integer defaultOffsetDays, // 기본 달력일 오프셋

            @Schema(description = "장기 과정의 달력일 오프셋", example = "-14")
            Integer longOffsetDays, // 장기 과정의 달력일 오프셋

            @Schema(description = "단기 과정의 달력일 오프셋", example = "-7")
            Integer shortOffsetDays, // 단기 과정의 달력일 오프셋

            @Schema(description = "업무 수행자 설명", example = "담당자")
            String performer, // 업무 수행자 설명

            @Schema(description = "사용하는 시스템 이름", example = "운영 시스템")
            String systemName, // 사용하는 시스템 이름

            @Schema(description = "화면 보조 문구", example = "과정 시작 7일 전")
            String displayText, // 화면 보조 문구

            @Schema(description = "리더 확인 필요 여부", example = "false")
            boolean requiresReview, // 리더 확인 필요 여부

            @Schema(description = "목록 표시 순서", example = "0")
            int sortOrder, // 목록 표시 순서

            @Schema(description = "업무 내용의 개정 번호", example = "1")
            int revision, // 업무 내용의 개정 번호

            @Schema(description = "템플릿 활성 여부", example = "true")
            boolean isActive, // 템플릿 활성 여부

            @Schema(description = "동시 수정 충돌을 검사할 JPA 버전", example = "0")
            long version, // 동시 수정 충돌을 검사할 JPA 버전

            @Schema(description = "연결된 태그 ID. 오름차순", example = "[]", defaultValue = "[]")
            List<String> tagIds, // 연결된 태그 ID. 오름차순

            @Schema(description = "연결된 문서 ID. 오름차순", example = "[]", defaultValue = "[]")
            List<String> documentIds // 연결된 문서 ID. 오름차순
    ) {
        // 참조 정보는 트랜잭션 안에서 문자열 ID로 변환
        public static TemplateInfo from(TaskTemplate template) {
            return new TemplateInfo(
                    template.getId().toString(),
                    template.getBusiness().getId().toString(),
                    template.getTemplateKey(),
                    template.getArea().getId().toString(),
                    template.getTitle(),
                    template.getPhase(),
                    template.getReferenceType(),
                    template.getDefaultOffsetDays(),
                    template.getLongOffsetDays(),
                    template.getShortOffsetDays(),
                    template.getPerformer(),
                    template.getSystemName(),
                    template.getDisplayText(),
                    template.isRequiresReview(),
                    template.getSortOrder(),
                    template.getRevision(),
                    template.isActive(),
                    template.getVersion(),
                    template.getTags().stream().map(tag -> tag.getId()).sorted().map(Object::toString).toList(),
                    template.getDocumentIds().stream().sorted().map(Object::toString).toList()
            );
        }
    }

    public record Updated(
            @Schema(description = "변경 후 템플릿 설정과 버전")
            TemplateInfo template, // 변경 후 템플릿 설정과 버전

            @Schema(description = "기존 과정의 업무 반영 결과")
            Recalculation recalculation // 기존 과정의 실제 반영 건수
    ) {
    }

    public record Recalculation(
            @Schema(description = "기존 TODO의 실질 변경 수")
            int updatedTaskCount, // 기존 TODO의 실질 변경 수

            @Schema(description = "변경된 TODO 중 최종 마감일 변경 수")
            int deadlineChangedTaskCount, // 변경된 TODO 중 최종 마감일 변경 수

            @Schema(description = "새로 생성한 업무 수")
            int createdTaskCount, // 새로 생성한 업무 수

            @Schema(description = "대체 처리한 기존 TODO 수")
            int supersededTaskCount, // 대체 처리한 기존 TODO 수

            @Schema(description = "원형 보존한 DONE·REVIEWED 수")
            int preservedCompletedTaskCount, // 원형 보존한 DONE·REVIEWED 수

            @Schema(description = "새로 저장한 불일치 수")
            int mismatchCount // 새로 저장한 불일치 수
    ) {
    }

    public record TemplatePage(
            @Schema(description = "현재 페이지의 템플릿 목록")
            List<TemplateInfo> items, // 현재 페이지의 템플릿 목록

            @Schema(description = "0부터 시작하는 페이지 번호", example = "0")
            int page, // 0부터 시작하는 페이지 번호

            @Schema(description = "요청한 페이지당 최대 항목 수", example = "20")
            int size, // 요청한 페이지당 최대 항목 수

            @Schema(description = "조건에 맞는 전체 템플릿 수", example = "1")
            long totalElements, // 조건에 맞는 전체 템플릿 수

            @Schema(description = "전체 페이지 수", example = "1")
            int totalPages // 전체 페이지 수
    ) {
    }
}

package com.team1.portal.domain.template.dto;

import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;

import java.util.List;

public record TemplateResponse(
        TemplateInfo template // 등록·상세 응답의 템플릿 정보
) {
    public record TemplateInfo(
            String id, // 템플릿 ID
            String businessId, // 소속 사업 ID
            String templateKey, // 사업 안에서 고유한 템플릿 키
            String areaId, // 업무 영역 ID
            String title, // 생성할 할 일의 제목
            String phase, // 업무 단계
            ReferenceType referenceType, // 날짜 계산 기준 또는 상시 구분
            Integer defaultOffsetDays, // 기본 달력일 오프셋
            Integer longOffsetDays, // 장기 과정의 달력일 오프셋
            Integer shortOffsetDays, // 단기 과정의 달력일 오프셋
            String performer, // 업무 수행자 설명
            String systemName, // 사용하는 시스템 이름
            String displayText, // 화면 보조 문구
            boolean requiresReview, // 리더 확인 필요 여부
            int sortOrder, // 목록 표시 순서
            int revision, // 업무 내용의 개정 번호
            boolean isActive, // 신규 할 일 생성에 사용할 활성 여부
            long version, // 동시 수정 충돌을 검사할 JPA 버전
            List<String> tagIds, // 연결된 태그 ID. 현재는 빈 배열
            List<String> documentIds // 연결된 문서 ID. 현재는 빈 배열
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
                    List.of(),
                    List.of()
            );
        }
    }

    public record TemplatePage(
            List<TemplateInfo> items, // 현재 페이지의 템플릿 목록
            int page, // 0부터 시작하는 페이지 번호
            int size, // 요청한 페이지당 최대 항목 수
            long totalElements, // 조건에 맞는 전체 템플릿 수
            int totalPages // 전체 페이지 수
    ) {
    }
}

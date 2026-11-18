package com.team1.portal.domain.document.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record DocumentTypeResponse(
        DocumentTypeInfo documentType // 현재 문서 종류 설정과 참조 집계
) {
    @Schema(name = "ManagedDocumentTypeInfo")
    public record DocumentTypeInfo(
            String id, // 기존 문서가 참조하는 종류 ID

            String name, // 표시 이름

            int sortOrder, // 작은 값부터 표시, 같으면 ID 순

            boolean isActive, // false면 문서 등록용 선택 목록에서 숨김

            long version, // 동시 변경 검사 버전

            long documentCount, // 삭제 표시된 문서도 포함한 참조 수

            boolean isInUse // 연결 문서가 하나라도 있으면 true
    ) {
    }

    @Schema(name = "DocumentTypeDeletionResponse")
    public record Deleted(
            String documentTypeId // 실제 삭제된 문서 종류 ID
    ) {
    }

    public record DocumentTypeList(
            List<DocumentTypeInfo> items // 표시 순서·ID순 전체 관리 목록
    ) {
        // 응답 생성 이후 목록 변경을 막는다.
        public DocumentTypeList {
            items = List.copyOf(items);
        }
    }
}

package com.team1.portal.domain.document.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record DocumentResponse(
        String id, // DB 문서 ID

        String title, // 문서 제목

        String documentTypeId, // 문서 종류 ID

        String documentTypeName, // 문서 종류 이름

        LocalDate effectiveDate, // 시행일, 없으면 null

        @Schema(allowableValues = {"FILE", "LINK"})
        String sourceType, // FILE 또는 기존 시드 LINK

        String originalFilename, // FILE 표시용 파일명

        String externalUrl, // LINK 주소, FILE이면 null

        @Schema(allowableValues = {"ALL", "SELECTED"})
        String businessScope, // ALL 또는 SELECTED

        List<String> businessIds, // ID 순으로 정렬한 공개 사업

        @Schema(description = "삭제 요청에 전달할 현재 내용 판")
        int contentRevision, // 삭제 요청에서 확인할 현재 내용 판

        @Schema(allowableValues = {"PENDING", "PROCESSING", "READY", "FAILED", "UNSUPPORTED"})
        String indexStatus, // PENDING·PROCESSING·READY·FAILED·UNSUPPORTED

        @Schema(description = "색인·삭제 정리 실패 코드. 실패가 없으면 null", nullable = true)
        String indexError, // 원문 없는 실패 코드, 없으면 null

        @Schema(description = "삭제 시각. 미삭제 문서는 null", nullable = true)
        Instant deletedAt, // 삭제 시각, 미삭제이면 null

        @Schema(description = "삭제된 문서의 색인·파일 정리가 남아 있는지 여부")
        boolean cleanupPending // 삭제 뒤 색인·파일 정리가 남아 있는지 여부
) {
    public record Page(
            List<DocumentResponse> items, // 현재 페이지 항목

            int page, // 현재 페이지

            int size, // 페이지 크기

            long totalElements, // 전체 항목 수

            long totalPages // 전체 페이지 수
    ) {
    }

    public record Types(
            List<Type> items // 활성 문서 종류 선택 목록
    ) {
    }

    public record Type(
            String id, // 활성 문서 종류 ID

            String name // 표시 이름
    ) {
    }
}

package com.team1.portal.domain.document.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record DocumentResponse(
        String id, // DB 문서 ID

        String title, // 문서 제목

        @Schema(description = "PDF 전체 쪽수. 미수집·외부 링크는 null", nullable = true)
        Integer pageCount, // 색인 성공 시 수집한 PDF 쪽수

        @Schema(description = "원본 파일 크기(바이트). 미수집·외부 링크는 null", nullable = true)
        Long fileSizeBytes, // 업로드 시 저장한 실제 파일 크기

        @Schema(description = "문서 최종 수정 시각. 색인 재시도 시각과 구분")
        Instant updatedAt, // 문서 최종 수정 시각

        @Schema(description = "최초 등록자 ID와 현재 표시 이름")
        Author createdBy, // 문서 최초 등록자

        String documentTypeId, // 문서 종류 ID

        String documentTypeName, // 문서 종류 이름

        LocalDate effectiveDate, // 시행일, 없으면 null

        @Schema(allowableValues = {"FILE", "LINK"})
        String sourceType, // FILE 또는 외부 링크 LINK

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
    public record DeletionContext(
            String id, // 삭제 확인 대상 문서 ID

            String title, // 삭제 확인 창에 표시할 제목

            int contentRevision, // 삭제 요청에 전달할 현재 내용 판

            @Schema(description = "문서를 출처로 참조하는 전체 Q&A 수. 비활성 포함")
            long referencingQaCount // 조회 시점의 출처 참조 수. 삭제해도 Q&A 자체는 유지
    ) {
    }

    public record Replaced(
            String id, // 동일하게 유지되는 문서 ID

            int contentRevision, // 새로 저장한 내용 판

            String indexStatus // 교체·복원 후 PENDING, 색인 완료를 뜻하지 않음
    ) {
    }

    public record Version(
            int contentRevision, // 내용 판. 목록은 내림차순

            String sourceType, // FILE 또는 LINK

            String originalFilename, // 해당 판의 PDF 표시용 이름. LINK이면 null

            String externalUrl, // 해당 판의 외부 주소. FILE이면 null

            java.time.LocalDate effectiveDate, // 해당 판의 시행일. 미지정이면 null

            Long fileSizeBytes, // 원본 바이트 수. 미수집·LINK이면 null

            Integer pageCount, // PDF 쪽수. 미수집·LINK이면 null

            Author createdBy, // 해당 판 등록자 ID와 현재 이름

            Instant createdAt, // 해당 판 등록 시각

            boolean current // 현재 문서 내용 판인지 여부
    ) {
    }

    public record VersionPage(
            List<Version> items, // 내용 판 내림차순의 현재 페이지

            int page, // 0부터 시작하는 페이지 번호

            int size, // 요청한 페이지당 항목 수

            long totalElements, // 보존한 전체 판 수

            long totalPages // 전체 페이지 수
    ) {
    }

    public record Author(
            String id, // 최초 등록자 ID

            String name // 등록자의 현재 표시 이름
    ) {
    }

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

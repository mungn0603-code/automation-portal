package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record NlpQaListResponse(
        List<Item> items, // ID 오름차순의 Q&A 목록, 비활성 포함

        int page, // 현재 페이지

        int size, // 페이지당 항목 수

        long totalElements, // 전체 Q&A 수

        int totalPages // 전체 페이지 수
) {
    // 응답 후 목록이 변경되지 않도록 복사한다.
    public NlpQaListResponse {
        items = List.copyOf(items);
    }

    @Schema(name = "NlpQaItem")
    public record Item(
            String id, // Spring Q&A ID

            String qaKey, // NLP Q&A 키

            String question, // 등록 질문 원문

            String businessScope, // ALL / SELECTED

            List<Business> businesses, // 지정 공개 사업, ALL이면 빈 목록

            Source source, // 출처 문서와 쪽수, 문서가 없으면 null

            boolean active // Q&A 활성 상태
    ) {
        // 사업 목록을 변경 불가능하게 보관한다.
        public Item {
            businesses = List.copyOf(businesses);
        }
    }

    @Schema(name = "NlpQaBusiness")
    public record Business(
            String id, // 공개 사업 ID

            String name, // 사업 이름

            boolean active // 사업 활성 상태, 비활성도 조회
    ) {
    }

    @Schema(name = "NlpQaSource")
    public record Source(
            String documentId, // 출처 문서 ID

            String documentTitle, // 출처 문서 제목

            Integer page, // 출처 쪽수, 미지정이면 null

            boolean deleted // 출처 문서 삭제 여부
    ) {
    }
}

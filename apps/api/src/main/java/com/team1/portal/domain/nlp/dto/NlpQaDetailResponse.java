package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record NlpQaDetailResponse(
        String id, // 편집할 Spring Q&A ID

        @Schema(description = "Q&A와 같은 시점 기준의 전체 지식 판")
        long revision, // 전체 지식 판, NLP 반영 여부와 별개

        String qaKey, // NLP Q&A 키

        String question, // 등록 질문 원문

        String answer, // 답변 원문

        String businessScope, // ALL / SELECTED

        List<String> businessIds, // 공개 사업 ID, ALL이면 빈 목록

        String sourceDocumentId, // 출처 문서 ID, 없으면 null

        Integer sourcePage, // 출처 쪽수, 미지정이면 null

        boolean active // Q&A 활성 상태
) {
    // 응답 후 공개 사업 목록이 변경되지 않도록 복사한다.
    public NlpQaDetailResponse {
        businessIds = List.copyOf(businessIds);
    }
}

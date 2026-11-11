package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

import java.util.List;

public record NlpQaSaveRequest(
        @NotNull
        @Positive
        @Schema(description = "등록 화면 또는 편집 상세에서 조회한 전체 지식 판")
        Long revision, // 동시 변경을 확인할 전체 지식 판

        @NotBlank
        @Size(max = 100)
        @Schema(description = "NLP Q&A 키. 동일 키 중복 등록 불가")
        String qaKey, // NLP의 Q&A 식별 키

        @NotBlank
        @Schema(description = "등록 질문 원문")
        String question, // 줄바꿈을 포함해 저장할 질문 원문

        @NotBlank
        @Schema(description = "답변 원문")
        String answer, // 줄바꿈을 포함해 저장할 답변 원문

        @NotNull
        @Pattern(regexp = "ALL|SELECTED")
        @Schema(description = "ALL: 전체 공개, SELECTED: 지정 사업 공개")
        String businessScope, // Q&A 자체의 공개 범위

        @NotNull
        @Schema(description = "활성 사업 ID 목록. ALL이면 빈 목록, SELECTED이면 중복 없이 1개 이상")
        List<@NotNull @Pattern(regexp = "[1-9][0-9]*") String> businessIds, // 공개 사업 ID

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "삭제되지 않은 출처 문서 ID. 생략·null이면 출처 없음")
        String sourceDocumentId, // 출처 문서 ID, 없으면 null

        @Positive
        @Schema(description = "출처 쪽수. 문서 지정 시에만 양수 또는 null")
        Integer sourcePage, // 출처 문서 내 쪽수, 미지정이면 null

        @NotNull
        @Schema(description = "Q&A 활성 상태")
        Boolean active // Q&A 활성 여부
) {
}

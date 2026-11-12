package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record NlpIntentDetailResponse(
        String id, // 편집할 Spring 의도 ID

        @Schema(description = "조회한 내용의 전체 지식 판. 통합 저장 시 그대로 전달")
        long revision, // 의도·예시와 같은 스냅샷의 전체 지식 판

        String intentKey, // NLP 의도 키

        String name, // 관리 화면 표시 이름

        String businessScope, // ALL / SELECTED

        List<String> businessIds, // 공개 사업 ID, ALL이면 빈 목록

        String targetType, // QA / DOC / SCREEN

        String qaId, // QA 대상 ID, 다른 종류면 null

        String documentId, // 문서 대상 ID, 다른 종류면 null

        String path, // SCREEN 내부 경로, 다른 종류면 null

        boolean active, // 의도 활성 상태

        @Schema(description = "ID 순의 전체 예시. 페이지 구분 없이 편집 초기값으로 사용")
        List<NlpIntentExamplesResponse.Example> examples // 현재 의도의 전체 예시, 없으면 빈 목록
) {
    // 응답 후 사업·예시 목록이 변경되지 않도록 복사한다.
    public NlpIntentDetailResponse {
        businessIds = List.copyOf(businessIds);
        examples = List.copyOf(examples);
    }
}

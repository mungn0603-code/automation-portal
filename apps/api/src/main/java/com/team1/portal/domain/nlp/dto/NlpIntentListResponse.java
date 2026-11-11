package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record NlpIntentListResponse(
        List<Item> items, // ID 오름차순의 의도 목록

        int page, // 현재 페이지

        int size, // 페이지당 항목 수

        long totalElements, // 전체 의도 수. 비활성 포함

        int totalPages // 전체 페이지 수
) {
    // 응답 생성 후 목록이 바뀌지 않도록 복사한다.
    public NlpIntentListResponse {
        items = List.copyOf(items);
    }

    @Schema(name = "NlpIntentItem")
    public record Item(
            String id, // Spring 의도 ID

            String intentKey, // NLP 의도 키

            String name, // 관리자 표시 이름

            String businessScope, // ALL / SELECTED

            List<Business> businesses, // 지정 공개 사업. 공통은 빈 목록

            Target target, // 의도와 연결된 Q&A·문서·화면

            boolean active, // 의도 활성 상태

            long exampleCount // 등록된 예시 질문 수
    ) {
        // 공개 사업 목록을 변경 불가능하게 보관한다.
        public Item {
            businesses = List.copyOf(businesses);
        }
    }

    @Schema(name = "NlpIntentBusiness")
    public record Business(
            String id, // 공개 사업 ID

            String name, // 사업 이름

            boolean active // 사업 활성 상태. 비활성도 관리 목록에 포함
    ) {
    }

    @Schema(name = "NlpIntentTarget")
    public record Target(
            String type, // QA / DOC / SCREEN

            String qaId, // QA의 Spring ID. 다른 종류는 null

            String qaKey, // QA의 NLP 키. 다른 종류는 null

            String documentId, // DOC의 Spring 문서 ID. 다른 종류는 null

            String documentTitle, // DOC 문서 제목. 다른 종류는 null

            String path // SCREEN 내부 경로. 다른 종류는 null
    ) {
    }
}

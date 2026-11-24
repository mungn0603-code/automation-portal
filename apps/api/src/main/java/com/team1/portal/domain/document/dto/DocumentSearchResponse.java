package com.team1.portal.domain.document.dto;

import java.util.List;

public record DocumentSearchResponse(
        List<Passage> results, // 유사도 순으로 반환된 문서 구절

        boolean hasMore, // NLP 검색 결과에 다음 구절이 있는지 여부

        List<String> notIndexedDocumentIds // 열람 가능하지만 NLP 색인에 없는 문서 ID
) {
    public record Passage(
            String documentId, // 구절이 속한 문서 ID

            String documentTitle, // 문서 제목

            int page, // 1부터 시작하는 PDF 쪽 번호

            String quote, // PDF에서 찾은 원문 구절

            double score // 코사인 유사도
    ) {
    }
}

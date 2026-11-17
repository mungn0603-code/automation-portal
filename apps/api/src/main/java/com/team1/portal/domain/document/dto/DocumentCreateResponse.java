package com.team1.portal.domain.document.dto;

public record DocumentCreateResponse(
        String id, // 생성한 문서 ID

        String indexStatus // PDF는 PENDING, LINK는 READY. LINK의 본문 검색 지원을 뜻하지 않음
) {
}

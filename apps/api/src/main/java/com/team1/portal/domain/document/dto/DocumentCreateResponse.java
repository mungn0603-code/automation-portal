package com.team1.portal.domain.document.dto;

public record DocumentCreateResponse(
        String id, // 생성한 문서 ID

        String indexStatus // 초기 PENDING. 파일 저장 성공과 검색 가능 상태는 별개
) {
}

package com.team1.portal.domain.document.event;

public record DocumentIndexRequested(
        long documentId // 반영 또는 정리가 필요한 문서 ID
) {
}

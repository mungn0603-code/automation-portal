package com.team1.portal.domain.nlp.event;

public record NlpKnowledgeChanged(
        long revision // 저장 트랜잭션에서 확정할 원본 판
) {
}

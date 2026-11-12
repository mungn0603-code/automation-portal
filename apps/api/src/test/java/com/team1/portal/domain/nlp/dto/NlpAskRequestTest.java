package com.team1.portal.domain.nlp.dto;

import org.junit.jupiter.api.Test;


import static org.junit.jupiter.api.Assertions.*;

class NlpAskRequestTest {
    // 허용 목록 누락을 전체 허용으로 해석하지 않고 빈 목록으로 정규화한다.
    @Test
    void normalizesMissingAllowListsToEmpty() {
        var request = new NlpAskRequest("질문", null, null, null, false, false);

        assertTrue(request.allowedDocIds().isEmpty());
        assertTrue(request.allowedQaKeys().isEmpty());
    }
}

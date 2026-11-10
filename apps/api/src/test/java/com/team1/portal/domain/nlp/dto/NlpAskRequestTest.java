package com.team1.portal.domain.nlp.dto;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NlpAskRequestTest {
    // 허용 목록 누락을 전체 허용으로 해석하지 않고 빈 목록으로 정규화한다.
    @Test
    void normalizesMissingAllowListsToEmpty() {
        var request = new NlpAskRequest("질문", null, null, null, false, false);

        assertTrue(request.allowedDocIds().isEmpty());
        assertTrue(request.allowedQaKeys().isEmpty());
    }

    // 후보 선택과 해당 없음은 같은 요청에서 동시에 알릴 수 없다.
    @Test
    void rejectsConflictingSelections() {
        assertThrows(IllegalArgumentException.class, () -> new NlpAskRequest(
                "질문", List.of(), List.of(), "chat-1", true, true
        ));
    }
}

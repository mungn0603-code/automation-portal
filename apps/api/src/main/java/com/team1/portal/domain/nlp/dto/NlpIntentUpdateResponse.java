package com.team1.portal.domain.nlp.dto;

import java.util.List;

public record NlpIntentUpdateResponse(
        String id, // 수정한 의도 ID

        long revision, // 저장 후 전체 지식 판, 무변경이면 현재 판 유지

        List<NlpIntentExamplesResponse.Example> examples // 신규 ID를 포함한 저장 후 전체 예시, ID 순
) {
}

package com.team1.portal.domain.nlp.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record NlpEvalResponse(
        @JsonProperty("answer_threshold")
        double answerThreshold, // 현재 즉답 기준

        @JsonProperty("clarify_threshold")
        double clarifyThreshold, // 현재 되묻기 기준

        int scored, // 정답 의도가 있어 포함률에 넣은 문항 수

        int hits, // 그중 상위 3개 의도에 정답이 있는 문항 수

        @JsonProperty("unknown_intents")
        List<String> unknownIntents, // 현재 지식에 없는 정답 의도 키

        List<Row> rows // 입력 순서대로의 문항별 결과
) {
    public record Row(
            @JsonProperty("masked_query")
            String maskedQuery, // 개인정보가 가려진 질문

            String expected, // 입력한 정답 의도. 비었거나 답 없음·개인정보 경고일 수 있음

            List<String> top3, // 상위 의도 키. 최대 3개

            boolean hit, // 정답 의도가 top3에 있으면 true

            String status, // answered / clarify / no_answer / pii_warning

            @JsonProperty("top_score")
            Double topScore // 근거 최고점 원점수. 개인정보 경고면 null. 기준값 비교에 반올림하지 않고 쓴다
    ) {
    }
}

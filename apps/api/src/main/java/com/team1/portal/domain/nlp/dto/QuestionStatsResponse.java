package com.team1.portal.domain.nlp.dto;

import java.time.Instant;
import java.util.List;

public record QuestionStatsResponse(
        Instant from, // 집계 시작 시각(포함)

        Instant to, // 집계 끝 시각(제외). 요청 시각

        Counts counts, // 일반 질문 결과별 건수와 선택 알림 건수

        List<IntentCount> topIntents, // 답한 질문의 의도별 건수 상위 10개

        List<QueryCount> topNoAnswer // 답 없음 질문의 마스킹 문장별 건수 상위 10개
) {
    public QuestionStatsResponse {
        topIntents = List.copyOf(topIntents);
        topNoAnswer = List.copyOf(topNoAnswer);
    }

    public record Counts(
            long questions, // 일반 질문 수. 선택 알림 제외

            long answered, // 바로 답한 질문

            long clarify, // 후보를 보여 준 질문

            long noAnswer, // 답 없음 질문

            long piiWarning, // 개인정보 경고 질문

            long candidateSelected, // 후보 중 하나를 고른 알림

            long noneSelected // 후보 중 해당 없음을 고른 알림
    ) {
    }

    public record IntentCount(
            String intentKey, // 당시 최종 의도 키

            String name, // 현재 의도 이름. 지금은 없는 의도면 null

            long count // 답한 질문 수
    ) {
    }

    public record QueryCount(
            String maskedQuery, // 개인정보가 가려진 질문 문장

            long count, // 같은 문장의 답 없음 횟수

            Instant lastAskedAt // 마지막으로 받은 시각
    ) {
    }
}

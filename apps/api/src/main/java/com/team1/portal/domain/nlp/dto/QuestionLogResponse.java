package com.team1.portal.domain.nlp.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record QuestionLogResponse(
        List<Item> items, // 현재 필터의 질문·선택 알림 기록

        int page, // 현재 페이지. 0부터 시작

        int size, // 요청한 페이지 크기

        long totalElements, // 필터에 해당하는 전체 행 수. 질문 수 통계와 구분

        int totalPages // 전체 페이지 수
) {
    // 조회 결과를 복사해 응답 생성 후 목록이 바뀌지 않게 한다.
    public QuestionLogResponse {
        items = List.copyOf(items);
    }

    public record Item(
            String id, // 단일 기록 ID

            String userId, // 질문 당시 사용자 ID

            String businessId, // 질문 당시 선택 사업 ID

            UUID conversationId, // 채팅창 ID. 사용자·사업과 함께 구분

            String requestType, // QUESTION / CANDIDATE_SELECTED / NONE_SELECTED

            String maskedQuery, // 개인정보가 가려진 현재 질문

            String status, // answered / clarify / no_answer / pii_warning

            String intent, // 당시 최종 의도. 없으면 null

            Double confidence, // 당시 현재 질문 단독 점수. 없으면 null

            boolean contextUsed, // 직전 문맥 사용 여부

            String handledBy, // 최초 처리 관리자 ID. 미처리는 null

            Instant handledAt, // 최초 처리 시각. 미처리는 null

            Instant createdAt // 서버 기록 시각
    ) {
    }
}

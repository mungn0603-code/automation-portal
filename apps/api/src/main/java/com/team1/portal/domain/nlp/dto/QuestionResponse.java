package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

public record QuestionResponse(
        UUID conversationId, // 현재 채팅창 ID. 이어지는 요청에 동일 값 전달

        @Schema(allowableValues = {"answered", "clarify", "no_answer", "pii_warning"})
        String status, // 답변·되묻기·답 없음·개인정보 경고 구분

        Evidence answer, // 즉답 근거. 후보 선택 알림에서는 null

        List<Evidence> candidates, // 되묻기 후보. 반환 순서 유지

        Guide guide, // 화면 안내. 안내가 없으면 null

        boolean contextUsed // 이전 문맥을 사용한 되묻기이면 true
) {
    // 후보 목록을 복사해 응답 생성 후 변경을 막는다.
    public QuestionResponse {
        candidates = List.copyOf(candidates);
    }

    public record Evidence(
            @Schema(allowableValues = {"QA", "DOC", "SCREEN"})
            String type, // 등록 답변·문서 구절·내부 화면

            String label, // 후보 표시 이름

            String text, // QA 등록 답변. 다른 종류는 null

            String docTitle, // 출처 문서명. 출처가 없으면 null

            Integer page, // 출처 쪽. 출처가 없으면 null

            String quote, // 출처 원문 구절. 출처가 없으면 null

            String docId, // 열람 가능한 문서 ID. 없거나 권한 밖이면 null

            String path, // SCREEN의 내부 상대 경로. 다른 종류는 null

            String qaKey // QA 식별 키. 다른 종류는 null
    ) {
    }

    public record Guide(
            @Schema(allowableValues = {"more", "rephrase", "contact"})
            String kind, // 추가 질문·재질문·담당자 문의 안내

            String text // 화면에 표시할 안내 문구
    ) {
    }
}

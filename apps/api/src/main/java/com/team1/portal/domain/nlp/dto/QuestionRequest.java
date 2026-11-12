package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.util.UUID;

public record QuestionRequest(
        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "선택한 활성 사업 ID", example = "1")
        String businessId, // 사용자의 현재 선택 사업. 허용 자료는 서버가 조회

        @NotBlank
        @Schema(description = "현재 질문. 유니코드 코드 포인트 기준 최대 500자", maxLength = 500)
        String query, // NLP로만 전달하며 로그·DB에 원문 저장하지 않음

        @Schema(description = "채팅창 ID. 첫 질문은 생략하고 응답값을 다음 요청부터 사용")
        UUID conversationId, // null이면 서버가 새 대화 ID 생성

        @Schema(description = "되묻기에서 해당 없음 선택", defaultValue = "false")
        Boolean noneSelected, // 생략·null이면 false. 후보 선택과 동시에 true 불가

        @Schema(description = "되묻기 후보 선택 알림", defaultValue = "false")
        Boolean candidateSelected // 생략·null이면 false. 이미 받은 후보를 화면에 표시한 뒤 알림
) {
    // 선택 입력을 생략하거나 null로 보내면 일반 질문으로 처리한다.
    public QuestionRequest {
        noneSelected = Boolean.TRUE.equals(noneSelected);
        candidateSelected = Boolean.TRUE.equals(candidateSelected);
    }
}

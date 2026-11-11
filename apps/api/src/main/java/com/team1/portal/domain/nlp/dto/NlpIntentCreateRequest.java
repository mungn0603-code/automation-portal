package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

import java.util.List;

public record NlpIntentCreateRequest(
        @NotNull
        @Positive
        @Schema(description = "조회한 전체 지식 판. 충돌 시 최신 판을 확인한 뒤 재요청")
        Long revision, // 조회한 전체 지식 판

        @NotBlank
        @Size(max = 100)
        @Schema(description = "NLP 의도 키. 동일 키 중복 등록 불가")
        String intentKey, // NLP 의도 키

        @NotBlank
        @Size(max = 255)
        @Schema(description = "관리 화면 표시 이름")
        String name, // 표시 이름

        @NotNull
        @Pattern(regexp = "ALL|SELECTED")
        @Schema(description = "ALL: 전체 공개, SELECTED: 지정 사업 공개")
        String businessScope, // 전체 또는 지정 사업 공개

        @NotNull
        @Schema(description = "활성 사업 ID 목록. ALL이면 빈 목록, SELECTED이면 중복 없이 1개 이상")
        List<@NotNull @Pattern(regexp = "[1-9][0-9]*") String> businessIds, // 지정 사업 ID, ALL이면 빈 목록

        @NotNull
        @Pattern(regexp = "QA|DOC|SCREEN")
        @Schema(description = "QA / DOC / SCREEN. 해당 종류의 연결 값만 지정")
        String targetType, // 답변 대상 종류

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "QA 대상 ID. 다른 종류면 null")
        String qaId, // QA 대상 ID, 다른 종류면 null

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "삭제되지 않은 문서 ID. 다른 종류면 null")
        String documentId, // 문서 대상 ID, 다른 종류면 null

        @Schema(description = "SCREEN 내부 경로. /로 시작하며 // 시작·외부 URL·역슬래시·제어 문자 불가")
        String path, // SCREEN의 내부 경로, 다른 종류면 null

        @NotNull
        @Schema(description = "의도 활성 상태")
        Boolean active, // 의도 활성 상태

        @NotNull
        @Schema(description = "초기 예시 원문. 빈 목록 허용, 동일 원문 중복 불가")
        List<@NotBlank @Size(max = 500) String> examples // 초기 예시 원문, 빈 목록 허용
) {
}

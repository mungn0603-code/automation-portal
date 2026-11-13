package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

public record NlpKnowledgeSyncResponse(
        long revision, // Spring 원본 판

        @Schema(allowableValues = {"PENDING", "SYNCING", "SYNCED", "RETRYING", "FAILED"})
        String status, // PENDING·SYNCING·SYNCED·RETRYING·FAILED

        @Schema(description = "마지막으로 확인한 NLP 판. 미확인이면 null", nullable = true)
        Long nlpRevision, // 마지막으로 확인한 NLP 판. 미확인·시드 시작이면 null

        int attempts, // 현재 원본 판의 연속 실패 횟수. 성공·새 변경·수동 재시도 시 초기화

        String error, // 원문 없는 실패 코드. 정상·대기이면 null

        Instant checkedAt, // 마지막 반영·상태 확인 시도 시각. 미시도이면 null

        Instant nextAttemptAt // 다음 시도 가능 시각. FAILED에서는 상태 확인 시각
) {
}

package com.team1.portal.domain.nlp.dto;

import java.time.Instant;

public record QuestionRetentionResponse(
        long version, // 설정 버전. 실제 변경 시 증가

        Integer retentionDays, // null은 삭제 안 함, 양수는 보관 일수

        String updatedBy, // 마지막 변경 관리자 ID. 초기 설정은 null

        Instant updatedAt // 초기 생성 또는 마지막 변경 시각
) {
}

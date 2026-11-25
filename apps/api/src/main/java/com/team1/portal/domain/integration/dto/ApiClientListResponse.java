package com.team1.portal.domain.integration.dto;

import java.time.Instant;
import java.util.List;

public record ApiClientListResponse(
        List<Item> items // 최근 발급 순으로 정렬한 토큰 관리 정보
) {
    public record Item(
            String id, // 폐기에 사용할 발급 ID

            String name, // 외부 연동 이름

            String scope, // 허용된 읽기 권한

            List<String> businesses, // 접근 가능한 사업 ID

            Instant issuedAt, // 발급 시각

            Instant revokedAt // 폐기 시각, 유효한 토큰은 null
    ) {
    }
}

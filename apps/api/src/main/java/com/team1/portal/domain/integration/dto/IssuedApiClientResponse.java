package com.team1.portal.domain.integration.dto;

import java.time.Instant;
import java.util.List;

public record IssuedApiClientResponse(
        String id, // 폐기에 사용할 발급 ID

        String name, // 외부 연동 이름

        String scope, // 허용된 읽기 권한

        List<String> businesses, // 접근 가능한 사업 ID

        Instant issuedAt, // 발급 시각

        String token // 발급 응답에서 한 번만 제공하는 토큰 원문
) {
    // 토큰 원문이 응답 객체의 문자열 표현으로 노출되는 것을 막는다.
    @Override
    public String toString() {
        return "IssuedApiClientResponse[id=" + id + "]";
    }
}

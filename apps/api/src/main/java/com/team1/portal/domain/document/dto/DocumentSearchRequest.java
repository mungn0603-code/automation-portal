package com.team1.portal.domain.document.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

public record DocumentSearchRequest(
        @NotBlank
        String businessId, // 검색할 활성 사업 ID

        @NotBlank
        String query, // 공백이 아닌 검색어 최대 500자

        @Min(1)
        @Max(50)
        Integer limit, // 구절 수, 생략 시 10

        @Min(0)
        Integer offset // 건너뛸 구절 수, 생략 시 0
) {
    // 페이징 인자를 생략하면 첫 10개 구절을 요청한다.
    public DocumentSearchRequest {
        limit = limit == null ? 10 : limit;
        offset = offset == null ? 0 : offset;
    }
}

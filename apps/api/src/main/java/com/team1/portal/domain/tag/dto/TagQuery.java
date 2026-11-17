package com.team1.portal.domain.tag.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record TagQuery(
        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        String businessId, // 태그를 조회할 활성 사업 ID

        @Min(0)
        @Schema(defaultValue = "0")
        Integer page, // 0부터 시작, 생략 시 첫 페이지

        @Min(1)
        @Max(100)
        @Schema(defaultValue = "20")
        Integer size, // 페이지당 1~100개, 생략 시 20개

        @Pattern(regexp = "active|inactive|all")
        @Schema(description = "태그 선택 상태", defaultValue = "active")
        String state // 생략 시 활성, 관리 시 inactive/all로 비활성 항목 조회
) {
    // 생략한 페이지 조건을 기본값으로 정규화한다.
    public TagQuery {
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
        state = state == null ? "active" : state;
    }
}

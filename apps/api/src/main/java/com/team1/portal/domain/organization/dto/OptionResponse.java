package com.team1.portal.domain.organization.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record OptionResponse(
        @Schema(description = "선택 가능한 항목. 없으면 빈 배열")
        List<Item> items // 선택 가능한 항목. 없으면 빈 배열
) {
    // 응답 목록을 복사해 생성 후 외부 변경 차단
    public OptionResponse {
        items = List.copyOf(items);
    }

    @Schema(name = "OptionItem")
    public record Item(
            @Schema(description = "사업·조직·영역의 문자열 ID")
            String id, // 사업·조직·영역의 문자열 ID
            @Schema(description = "선택 화면에 표시할 이름")
            String name // 선택 화면에 표시할 이름
    ) {
    }
}

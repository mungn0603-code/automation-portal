package com.team1.portal.domain.nlp.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

public record QuestionStatsQuery(
        @Pattern(regexp = "[1-9][0-9]{0,17}")
        @Schema(description = "선택 사업 ID. 생략하면 비활성 사업을 포함한 전체 사업")
        String businessId, // 선택 필터. 없는 사업이면 모두 0

        @Min(1)
        @Max(365)
        @Schema(description = "최근 며칠을 집계할지, 1~365", defaultValue = "30")
        Integer days // 생략 시 30일
) {
    // 기간을 생략하면 최근 30일로 정규화한다.
    public QuestionStatsQuery {
        days = days == null ? 30 : days;
    }
}

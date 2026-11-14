package com.team1.portal.domain.organization.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

public record OptionQuery(
        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "선택한 활성 사업 ID")
        String businessId, // 범위를 조회할 활성 사업

        @Pattern(regexp = "registration|read")
        @Schema(description = "registration은 관리자 등록용, read는 현재 권한의 조회용", defaultValue = "registration",
                allowableValues = {"registration", "read"})
        String purpose, // 기존 등록 화면의 기본 동작 유지

        @Pattern(regexp = "mine|all")
        @Schema(description = "조회용 범위. mine은 현재 배정 영역, all은 조회 가능한 전체", defaultValue = "all",
                allowableValues = {"mine", "all"})
        String scope // read에서 사용하며 생략 시 all
) {
    // 기존 관리자 등록용 기본값과 조회 범위 기본값을 적용한다.
    public OptionQuery {
        purpose = purpose == null ? "registration" : purpose;
        scope = scope == null ? "all" : scope;
    }
}

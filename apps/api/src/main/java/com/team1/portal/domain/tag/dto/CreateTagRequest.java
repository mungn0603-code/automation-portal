package com.team1.portal.domain.tag.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateTagRequest(
        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        String businessId, // 태그를 등록할 활성 사업 ID

        @NotBlank
        @Size(max = 50)
        @Schema(description = "앞뒤 공백 제거 후 1~50자, 사업 안에서 중복 불가")
        String name // 태그 표시 이름
) {
    // 앞뒤 공백을 제거한 이름에 길이·중복 조건을 적용한다.
    public CreateTagRequest {
        name = name == null ? null : name.trim();
    }
}

package com.team1.portal.domain.integration.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

public record IssueApiClientRequest(
        @NotBlank
        @Size(max = 100)
        String name, // 외부 연동을 식별하는 이름

        @NotNull
        @Pattern(regexp = "COURSE_SUMMARY_READ")
        String scope, // 과정 요약 읽기 권한

        @NotEmpty
        List<@NotNull @Pattern(regexp = "[1-9][0-9]*") String> businesses // 접근을 허용할 사업 ID
) {
    // 입력 이름의 앞뒤 공백을 제거한 뒤 검증한다.
    public IssueApiClientRequest {
        if (name != null) {
            name = name.strip();
        }
    }
}

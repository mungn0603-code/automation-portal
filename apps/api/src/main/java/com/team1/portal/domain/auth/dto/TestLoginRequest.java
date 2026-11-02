package com.team1.portal.domain.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.Locale;

public record TestLoginRequest(
        @NotBlank(message = "이메일을 입력해 주세요.")
        @Email(message = "이메일 형식을 확인해 주세요.")
        @Size(max = 255, message = "이메일은 255자 이하여야 합니다.")
        String email,

        @NotEmpty(message = "비밀번호를 입력해 주세요.")
        String password,

        String name
) {
    public TestLoginRequest {
        if (email != null) {
            email = email.strip().toLowerCase(Locale.ROOT); // 실행 환경 언어에 영향 받지 않음
        }

        if (name != null) {
            name = name.strip();
        }
    }

    @Override
    public String toString() { // record의 기본 toString에 비밀번호도 포함되므로 재정의
        return "TestLoginRequest[REDACTED]";
    }
}

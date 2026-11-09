package com.team1.portal.domain.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.Locale;
import io.swagger.v3.oas.annotations.media.Schema;

public record TestLoginRequest(
        @Schema(description = "개발용 시드 계정 이메일. 신규 이메일은 승인 대기로 생성", example = "admin01@example.com")
        @NotBlank(message = "이메일을 입력해 주세요.")
        @Email(message = "이메일 형식을 확인해 주세요.")
        @Size(max = 255, message = "이메일은 255자 이하여야 합니다.")
        String email, // 로그인할 사용자 이메일

        @Schema(description = "서버 TEST_LOGIN_PASSWORD와 같은 공통 시험 비밀번호. 공유된 개발 설정 참조",
                accessMode = Schema.AccessMode.WRITE_ONLY, format = "password")
        @NotEmpty(message = "비밀번호를 입력해 주세요.")
        String password, // 공통 시험 비밀번호

        @Schema(description = "신규 이메일에만 필수. 기존 사용자의 이름은 변경하지 않음", example = "테스트 사용자")
        String name // 신규 사용자의 표시 이름
) {
    // 이메일 대소문자와 이름 앞뒤 공백 정리
    public TestLoginRequest {
        if (email != null) {
            email = email.strip().toLowerCase(Locale.ROOT); // 실행 환경 언어에 영향 받지 않음
        }

        if (name != null) {
            name = name.strip();
        }
    }

    // 로그에 비밀번호가 포함되지 않도록 record 기본 출력 대체
    @Override
    public String toString() { // record의 기본 toString에 비밀번호도 포함되므로 재정의
        return "TestLoginRequest[REDACTED]";
    }
}

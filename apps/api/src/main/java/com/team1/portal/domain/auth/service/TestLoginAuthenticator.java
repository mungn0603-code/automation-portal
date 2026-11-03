package com.team1.portal.domain.auth.service;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

// 시험 비밀번호 확인만 담당. 사용자 조회·승인·세션 처리와 분리
@Component
public class TestLoginAuthenticator {
    private final boolean enabled;
    private final byte[] expectedPassword;

    public TestLoginAuthenticator(
            @Value("${portal.auth.mode}") String mode,
            @Value("${portal.auth.test-password}") String password
    ) {
        enabled = "test".equals(mode);
        if (enabled && (password == null || password.isBlank())) {
            throw new IllegalStateException("시험 로그인 모드에서는 TEST_LOGIN_PASSWORD 설정이 필요합니다.");
        }
        // 시험 모드가 아니면 비밀번호를 보관하지 않음
        expectedPassword = enabled ? password.getBytes(StandardCharsets.UTF_8) : new byte[0];
    }

    public void verify(String password) {
        if (!enabled) {
            throw new BusinessException(ErrorCode.TEST_LOGIN_DISABLED);
        }
        // 입력값을 다듬지 않고 비교. 비밀번호는 오류 메시지에 포함하지 않음
        if (password == null || !MessageDigest.isEqual(
                expectedPassword, password.getBytes(StandardCharsets.UTF_8))) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }
    }
}

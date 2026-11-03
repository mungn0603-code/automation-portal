package com.team1.portal.domain.auth.service;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TestLoginAuthenticatorTest {
    // 시험 모드에서 공통 비밀번호가 일치하면 인증 성공
    @Test
    void acceptsMatchingPasswordInTestMode() {
        var auth = new TestLoginAuthenticator("test", "시험용-password");
        assertDoesNotThrow(() -> auth.verify("시험용-password"));
    }

    // 틀린 비밀번호·누락·빈 값은 동일한 인증 오류로 거부
    @Test
    void rejectsWrongMissingOrEmptyPasswordWithSameError() {
        var auth = new TestLoginAuthenticator("test", "test-password");
        for (String input : new String[]{"wrong", "", null}) {
            var error = assertThrows(BusinessException.class, () -> auth.verify(input));
            assertEquals(ErrorCode.INVALID_CREDENTIALS, error.getErrorCode());
            assertFalse(error.getMessage().contains("test-password"));
        }
    }

    // 비밀번호 앞뒤 공백을 제거하지 않고 그대로 비교
    @Test
    void doesNotStripPasswordWhitespace() {
        var auth = new TestLoginAuthenticator("test", " test-password ");
        assertDoesNotThrow(() -> auth.verify(" test-password "));
        var error = assertThrows(BusinessException.class, () -> auth.verify("test-password"));
        assertEquals(ErrorCode.INVALID_CREDENTIALS, error.getErrorCode());
    }

    // 시험 모드에서만 비밀번호 설정 누락·공백을 시작 시 거부
    @Test
    void requiresNonBlankPasswordAtStartupOnlyInTestMode() {
        for (String password : new String[]{null, "", "   "}) {
            assertThrows(IllegalStateException.class,
                    () -> new TestLoginAuthenticator("test", password));
            assertDoesNotThrow(() -> new TestLoginAuthenticator("disabled", password));
        }
    }

    // 시험 모드가 아니면 비밀번호가 맞아도 시험 인증 거부
    @Test
    void rejectsVerificationOutsideTestModeEvenWithMatchingPassword() {
        for (String mode : new String[]{"disabled", "google", "TEST", ""}) {
            var auth = new TestLoginAuthenticator(mode, "test-password");
            var error = assertThrows(BusinessException.class, () -> auth.verify("test-password"));
            assertEquals(ErrorCode.TEST_LOGIN_DISABLED, error.getErrorCode());
        }
    }
}

package com.team1.portal.domain.auth.session;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 현재 사용자 조회와 업무 API에서 같은 세션 확인 규칙 사용
@Component
@RequiredArgsConstructor
public class AuthSession {
    public static final String USER_ID = "authenticatedUserId";
    private final AuthUserService authUserService;

    // 세션의 ID로 현재 DB 상태 조회. 삭제·비활성은 세션도 무효화
    public AuthResponse currentUser(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null) throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        if (!(session.getAttribute(USER_ID) instanceof Long userId)) {
            session.invalidate();
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        try {
            return authUserService.currentUser(userId);
        } catch (BusinessException error) {
            if (error.getErrorCode() == ErrorCode.UNAUTHENTICATED
                    || error.getErrorCode() == ErrorCode.ACCOUNT_INACTIVE) {
                session.invalidate();
            }
            throw error;
        }
    }
}

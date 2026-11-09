package com.team1.portal.domain.auth.session;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

// 현재 사용자 조회와 업무 API에서 같은 세션 확인 규칙 사용
@Component
@RequiredArgsConstructor
public class AuthSession {
    public static final String USER_ID = "authenticatedUserId";
    public static final String LOGGED_IN_AT = "authenticatedAt";
    public static final String LAST_USED_AT = "authenticatedLastUsedAt";
    public static final Duration IDLE_TIMEOUT = Duration.ofHours(4);
    public static final Duration MAX_LIFETIME = Duration.ofHours(12);

    private final AuthUserService authUserService;
    private final Clock clock;

    // 로그인 성공 시 기존 세션을 폐기하고 새 ID·로그인 시각·유휴 기준을 함께 저장
    public void start(HttpServletRequest request, Long userId) {
        var previous = request.getSession(false);
        if (previous != null) {
            previous.invalidate();
        }
        var now = clock.instant();
        var session = request.getSession(true);
        session.setMaxInactiveInterval(Math.toIntExact(IDLE_TIMEOUT.toSeconds()));
        session.setAttribute(USER_ID, userId);
        session.setAttribute(LOGGED_IN_AT, now);
        session.setAttribute(LAST_USED_AT, now);
    }

    // 세션의 ID로 현재 DB 상태 조회. 삭제·비활성은 세션도 무효화
    public AuthResponse currentUser(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        Long userId = requireValidSession(session);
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

    // 동시에 들어온 요청도 같은 시각 기준으로 만료를 검사하고 유휴 시각만 갱신
    private Long requireValidSession(HttpSession session) {
        try {
            synchronized (session) {
                var now = clock.instant();
                if (!(session.getAttribute(USER_ID) instanceof Long userId)
                        || !(session.getAttribute(LOGGED_IN_AT) instanceof Instant loggedInAt)
                        || !(session.getAttribute(LAST_USED_AT) instanceof Instant lastUsedAt)
                        || lastUsedAt.isBefore(loggedInAt)
                        || !now.isBefore(lastUsedAt.plus(IDLE_TIMEOUT))
                        || !now.isBefore(loggedInAt.plus(MAX_LIFETIME))) {
                    session.invalidate();
                    throw new BusinessException(ErrorCode.UNAUTHENTICATED);
                }
                session.setAttribute(LAST_USED_AT, now);
                return userId;
            }
        } catch (IllegalStateException exception) {
            // 다른 요청에서 이미 로그아웃한 세션도 같은 인증 오류로 처리
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
    }
}

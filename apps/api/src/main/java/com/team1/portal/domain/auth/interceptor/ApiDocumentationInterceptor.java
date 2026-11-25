package com.team1.portal.domain.auth.interceptor;

import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.web.servlet.HandlerInterceptor;

public class ApiDocumentationInterceptor implements HandlerInterceptor {
    private final AuthSession authSession;

    // 업무 API와 같은 세션 유효성 및 현재 계정 상태 검사를 사용한다.
    public ApiDocumentationInterceptor(AuthSession authSession) {
        this.authSession = authSession;
    }

    // Swagger 정적 리소스도 포함해 활성 관리자에게만 문서를 제공한다.
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");

        var user = authSession.currentUser(request).user();
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() != UserStatus.ACTIVE
                || user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return true;
    }
}

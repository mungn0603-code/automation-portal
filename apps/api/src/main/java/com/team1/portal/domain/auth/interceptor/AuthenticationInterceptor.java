package com.team1.portal.domain.auth.interceptor;

import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;

@Component
public class AuthenticationInterceptor implements HandlerInterceptor {
    public static final String CURRENT_USER = "authenticatedUser";
    private final AuthSession authSession;
    private final List<String> allowedOrigins;

    public AuthenticationInterceptor(AuthSession authSession,
                                     @Value("${portal.auth.allowed-origins}") List<String> allowedOrigins) {
        this.authSession = authSession;
        this.allowedOrigins = List.copyOf(allowedOrigins);
    }

    // 업무 컨트롤러 실행 전 현재 사용자·승인 상태와 변경 요청 Origin 확인
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod) || "OPTIONS".equals(request.getMethod())) return true;
        var user = authSession.currentUser(request).user();
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (!List.of("GET", "HEAD").contains(request.getMethod())) {
            String origin = request.getHeader("Origin");
            if (origin == null || !allowedOrigins.contains(origin)) {
                throw new BusinessException(ErrorCode.ORIGIN_NOT_ALLOWED);
            }
        }
        // 해당 요청 안에서 상세 권한 검사에 재사용할 현재 사용자 정보
        request.setAttribute(CURRENT_USER, user);
        return true;
    }
}

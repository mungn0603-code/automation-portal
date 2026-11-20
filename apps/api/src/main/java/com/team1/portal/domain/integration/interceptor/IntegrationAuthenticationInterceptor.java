package com.team1.portal.domain.integration.interceptor;

import com.team1.portal.domain.integration.service.ApiClientService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Collections;

@Component
@RequiredArgsConstructor
public class IntegrationAuthenticationInterceptor implements HandlerInterceptor {
    public static final String CLIENT_ID = "integrationClientId";
    private final ApiClientService service;

    // 외부 요약 경로에서는 Bearer 토큰으로만 인증한다.
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equals(request.getMethod())) {
            return true;
        }
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var headers = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        String authorization = headers.size() == 1 ? headers.getFirst() : null;
        service.authenticate(authorization, id -> request.setAttribute(CLIENT_ID, id));
        return true;
    }
}

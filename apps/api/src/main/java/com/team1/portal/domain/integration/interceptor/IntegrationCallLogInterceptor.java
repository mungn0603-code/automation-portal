package com.team1.portal.domain.integration.interceptor;

import com.team1.portal.domain.integration.repository.IntegrationCallLogRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;

@Component
@RequiredArgsConstructor
@Slf4j
public class IntegrationCallLogInterceptor implements HandlerInterceptor {
    private static final String REQUESTED_AT = IntegrationCallLogInterceptor.class.getName() + ".requestedAt";
    private final IntegrationCallLogRepository logs;
    private final Clock clock;

    // 인증보다 먼저 실행해 인증에 실패한 요약 호출도 기록할 수 있게 한다.
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod())) {
            request.setAttribute(REQUESTED_AT, clock.instant().atOffset(ZoneOffset.UTC));
        }
        return true;
    }

    // 예외 응답까지 확정된 뒤 최종 상태를 저장한다.
    @Override
    public void afterCompletion(
            HttpServletRequest request, HttpServletResponse response, Object handler, Exception exception
    ) {
        if (!(request.getAttribute(REQUESTED_AT) instanceof OffsetDateTime requestedAt)) {
            return;
        }
        var variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        String endpoint = variables instanceof Map<?, ?> path && path.containsKey("externalKey")
                ? "COURSE_DETAIL" : "COURSE_LIST";
        Long clientId = (Long) request.getAttribute(IntegrationAuthenticationInterceptor.CLIENT_ID);
        int status = exception != null && response.getStatus() < 400
                ? HttpServletResponse.SC_INTERNAL_SERVER_ERROR : response.getStatus();
        try {
            logs.insert(clientId, requestedAt, request.getMethod(), endpoint, status);
        } catch (DataAccessException error) {
            log.warn("연동 호출 기록 저장 실패: endpoint={}, status={}, error={}",
                    endpoint, status, error.getClass().getSimpleName());
        }
    }
}

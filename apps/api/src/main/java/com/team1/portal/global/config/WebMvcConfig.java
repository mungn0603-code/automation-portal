package com.team1.portal.global.config;

import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.interceptor.ApiDocumentationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.integration.interceptor.IntegrationAuthenticationInterceptor;
import com.team1.portal.domain.integration.interceptor.IntegrationCallLogInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {
    private static final String SUMMARY_LIST = "/api/integration/courses/summary";
    private static final String SUMMARY_DETAIL = "/api/integration/courses/{externalKey}/summary";

    private final IntegrationCallLogInterceptor integrationCallLog;
    private final IntegrationAuthenticationInterceptor integrationAuthentication;
    private final AuthenticationInterceptor authenticationInterceptor;
    private final AuthSession authSession;
    private final List<String> allowedOrigins;

    // 사용자 세션 인증과 외부 토큰 인증을 각 경로에 연결한다.
    public WebMvcConfig(
            AuthenticationInterceptor authenticationInterceptor,
            IntegrationAuthenticationInterceptor integrationAuthentication,
            IntegrationCallLogInterceptor integrationCallLog,
            AuthSession authSession,
            @Value("${portal.auth.allowed-origins}") List<String> allowedOrigins
    ) {
        this.authenticationInterceptor = authenticationInterceptor;
        this.integrationAuthentication = integrationAuthentication;
        this.integrationCallLog = integrationCallLog;
        this.authSession = authSession;
        this.allowedOrigins = List.copyOf(allowedOrigins);
    }

    // 허용된 프론트에서 쿠키를 포함해 API를 직접 호출하도록 CORS 설정
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOrigins(allowedOrigins.toArray(String[]::new))
                .allowedMethods("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("Content-Type", "Accept")
                .allowCredentials(true)
                .maxAge(3600);
    }

    // 업무 API는 기본 보호, 인증 진입·상태 확인·종료 경로만 예외
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authenticationInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/auth/test-login", "/api/auth/me", "/api/auth/logout", SUMMARY_LIST, SUMMARY_DETAIL
                );
        registry.addInterceptor(new ApiDocumentationInterceptor(authSession))
                .addPathPatterns(
                        "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs", "/v3/api-docs.yaml",
                        "/v3/api-docs/**", "/webjars/swagger-ui/**"
                );
        registry.addInterceptor(integrationCallLog).addPathPatterns(SUMMARY_LIST, SUMMARY_DETAIL);
        registry.addInterceptor(integrationAuthentication).addPathPatterns(SUMMARY_LIST, SUMMARY_DETAIL);
    }
}

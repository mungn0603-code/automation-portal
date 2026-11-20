package com.team1.portal.acceptance.custom.access;

import com.team1.portal.domain.auth.controller.AuthController;
import com.team1.portal.domain.integration.interceptor.IntegrationAuthenticationInterceptor;
import com.team1.portal.domain.integration.interceptor.IntegrationCallLogInterceptor;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.auth.service.TestLoginService;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.config.WebMvcConfig;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CustomAuthenticationInterceptorTest {

    private AnnotationConfigWebApplicationContext context;
    private AuthUserService users;
    private MockMvc mvc;
    private Clock clock;
    private static final Instant LOGIN_TIME = Instant.parse("2026-11-06T00:00:00Z");

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                Map.of("portal.auth.allowed-origins", "http://localhost:5173")));
        context.register(TestConfig.class);
        context.refresh();
        users = context.getBean(AuthUserService.class);
        clock = context.getBean(Clock.class);
        when(clock.instant()).thenReturn(LOGIN_TIME);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void close() {
        context.close();
    }

    @Configuration
    @EnableWebMvc
    @Import(WebMvcConfig.class)
    static class TestConfig {
        // 업무 세션과 CORS 테스트에서는 연동 API의 인터셉터를 대체한다.
        @Bean
        IntegrationAuthenticationInterceptor integrationAuthentication() {
            return mock(IntegrationAuthenticationInterceptor.class);
        }

        // 연동 경로의 호출 기록은 별도 테스트에서 검증한다.
        @Bean
        IntegrationCallLogInterceptor integrationCallLog() {
            return mock(IntegrationCallLogInterceptor.class);
        }

        @Bean AuthUserService users() { return mock(AuthUserService.class); }
        @Bean TestLoginService login() { return mock(TestLoginService.class); }
        @Bean Clock clock() { return mock(Clock.class); }
        @Bean AuthSession session(AuthUserService users, Clock clock) { return new AuthSession(users, clock); }
        @Bean AuthenticationInterceptor interceptor(AuthSession session) {
            return new AuthenticationInterceptor(session, List.of("http://localhost:5173"));
        }
        @Bean AuthController authController(TestLoginService login, AuthSession session) {
            return new AuthController(login, session, List.of("http://localhost:5173"), false);
        }
        @Bean ProbeController probe() { return new ProbeController(); }
        @Bean GlobalExceptionHandler errors() { return new GlobalExceptionHandler(); }
    }

    // T023: 승인 대기 계정의 업무 API 읽기·쓰기를 403으로 차단하고 세션 유지
    // 현재 사용자 조회는 mock이며 실제 인증 인터셉터·HTTP 응답을 검증
    // 승인 대기 계정이 업무 API 호출 - 거부 (업무 화면 접근 불가)
    @Test
    void T023_pendingCannotReadOrWriteBusinessData() throws Exception {
        when(users.currentUser(7L)).thenReturn(response(UserStatus.PENDING));
        var session = session();
        mvc.perform(get("/api/probe").session(session)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("APPROVAL_REQUIRED"));
        mvc.perform(post("/api/probe").session(session).header("Origin", "http://localhost:5173"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("APPROVAL_REQUIRED"));
        assertFalse(session.isInvalid());
    }

    // 실제 인증 세션과 같은 사용자 ID·시간 정보 준비
    private MockHttpSession session() {
        var session = new MockHttpSession();
        session.setAttribute(AuthSession.USER_ID, 7L);
        var now = clock.instant();
        session.setAttribute(AuthSession.LOGGED_IN_AT, now);
        session.setAttribute(AuthSession.LAST_USED_AT, now);
        return session;
    }

    private AuthResponse response(UserStatus status) {
        return new AuthResponse(new AuthResponse.UserInfo("7", "member@example.com", "사용자", status,
                null, List.of(), List.of()));
    }

    // 테스트에서만 등록하는 업무 API. 운영 소스에는 없음
    @RestController
    static class ProbeController {
        @GetMapping("/api/probe")
        String read(@RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user) {
            return user.id();
        }
        @PostMapping("/api/probe")
        String write() { return "ok"; }
        @GetMapping("/api/auth/future")
        String future() { return "ok"; }
    }
}

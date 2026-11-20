package com.team1.portal.global.config;

import com.team1.portal.domain.auth.controller.AuthController;
import com.team1.portal.domain.integration.interceptor.IntegrationAuthenticationInterceptor;
import com.team1.portal.domain.integration.interceptor.IntegrationCallLogInterceptor;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.auth.service.TestLoginService;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CorsConfigTest {
    private AnnotationConfigWebApplicationContext context;
    private TestLoginService login;
    private AuthUserService users;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test",
                Map.of("portal.auth.allowed-origins", "http://localhost:5173,http://localhost:5174")));
        context.register(TestConfig.class);
        context.refresh();
        login = context.getBean(TestLoginService.class);
        users = context.getBean(AuthUserService.class);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterEach
    void close() { context.close(); }

    // JSON POST 사전 요청은 세션 없이 통과하고 명시적 Origin·쿠키 허용 헤더 반환
    @Test
    void trustedPreflightAllowsCredentialedJsonPost() throws Exception {
        for (String origin : List.of("http://localhost:5173", "http://localhost:5174")) {
            var result = mvc.perform(options("/api/auth/test-login")
                            .header("Origin", origin).header("Access-Control-Request-Method", "POST")
                            .header("Access-Control-Request-Headers", "content-type"))
                    .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", origin))
                    .andExpect(header().string("Access-Control-Allow-Credentials", "true"))
                    .andExpect(header().exists("Access-Control-Allow-Headers")).andReturn();
            assertNull(result.getRequest().getSession(false));
        }
        verifyNoInteractions(login, users);
    }

    // 인증이 필요한 업무 경로의 사전 요청도 세션 검사 없이 처리
    @Test
    void protectedApiPreflightDoesNotRequireLogin() throws Exception {
        var result = mvc.perform(options("/api/probe").header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "content-type"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Credentials", "true"))
                .andReturn();
        assertNull(result.getRequest().getSession(false));
        verifyNoInteractions(login, users);
    }

    // 허용되지 않은 Origin의 사전 요청은 인증 서비스 호출 전 거부
    @Test
    void untrustedPreflightIsRejected() throws Exception {
        mvc.perform(options("/api/auth/test-login").header("Origin", "https://other.example.com")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "content-type"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        verifyNoInteractions(login, users);
    }

    // 실제 교차 Origin 로그인 응답에도 쿠키 허용 헤더와 로그인 세션 발급
    @Test
    void trustedLoginResponseAllowsCredentials() throws Exception {
        when(login.login(any())).thenReturn(response());
        var result = mvc.perform(post("/api/auth/test-login").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"member@example.com\",\"password\":\"test-password\"}"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true")).andReturn();
        assertNotNull(result.getRequest().getSession(false));
    }

    // 로그인 오류도 허용 Origin에서는 오류 본문을 읽을 수 있도록 CORS 헤더 유지
    @Test
    void authErrorIncludesCorsHeaders() throws Exception {
        when(login.login(any())).thenThrow(new BusinessException(ErrorCode.INVALID_CREDENTIALS));
        mvc.perform(post("/api/auth/test-login").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"member@example.com\",\"password\":\"wrong\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
    }

    // 브라우저가 보낸 기존 세션으로 현재 사용자 조회와 로그아웃 허용
    @Test
    void currentUserAndLogoutSupportCrossOriginSession() throws Exception {
        when(users.currentUser(7L)).thenReturn(response());
        var session = new MockHttpSession();
        session.setAttribute(AuthSession.USER_ID, 7L);
        var now = java.time.Instant.now();
        session.setAttribute(AuthSession.LOGGED_IN_AT, now);
        session.setAttribute(AuthSession.LAST_USED_AT, now);
        mvc.perform(get("/api/auth/me").session(session).header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk()).andExpect(header().string("Access-Control-Allow-Credentials", "true"));
        mvc.perform(post("/api/auth/logout").session(session).header("Origin", "http://localhost:5173"))
                .andExpect(status().isNoContent()).andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"));
        assertTrue(session.isInvalid());
    }

    // 허용되지 않은 Origin의 실제 요청도 인증 실행 전에 차단
    @Test
    void untrustedActualRequestIsRejected() throws Exception {
        mvc.perform(get("/api/auth/me").header("Origin", "https://other.example.com"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        verifyNoInteractions(users);
    }

    private AuthResponse response() {
        return new AuthResponse(new AuthResponse.UserInfo("7", "member@example.com", "사용자",
                UserStatus.ACTIVE, null, List.of(), List.of()));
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

        @Bean TestLoginService login() { return mock(TestLoginService.class); }
        @Bean AuthUserService users() { return mock(AuthUserService.class); }
        @Bean AuthSession session(AuthUserService users) { return new AuthSession(users, java.time.Clock.systemUTC()); }
        @Bean AuthenticationInterceptor authentication(AuthSession session) {
            return new AuthenticationInterceptor(session, List.of("http://localhost:5173", "http://localhost:5174"));
        }
        @Bean AuthController controller(TestLoginService login, AuthSession session) {
            return new AuthController(login, session, List.of("http://localhost:5173", "http://localhost:5174"), false);
        }
        @Bean ProbeController probe() { return new ProbeController(); }
        @Bean GlobalExceptionHandler errors() { return new GlobalExceptionHandler(); }
    }

    // 사전 요청 검증에만 사용하는 테스트 전용 업무 경로
    @RestController
    static class ProbeController {
        @PostMapping("/api/probe")
        String write() { return "ok"; }
    }

}

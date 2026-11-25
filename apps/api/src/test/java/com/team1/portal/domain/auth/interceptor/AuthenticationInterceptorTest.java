package com.team1.portal.domain.auth.interceptor;

import com.team1.portal.domain.auth.controller.AuthController;
import com.team1.portal.domain.integration.interceptor.IntegrationAuthenticationInterceptor;
import com.team1.portal.domain.integration.interceptor.IntegrationCallLogInterceptor;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.auth.service.TestLoginService;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.config.WebMvcConfig;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AuthenticationInterceptorTest {

    private AnnotationConfigWebApplicationContext context;
    private AuthUserService users;
    private TestLoginService login;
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
        login = context.getBean(TestLoginService.class);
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
    static class TestConfig implements WebMvcConfigurer {
        // 정적 리소스 핸들러도 관리자 제한을 통과해야 한다.
        @Override
        public void addResourceHandlers(ResourceHandlerRegistry registry) {
            registry.addResourceHandler("/swagger-ui/**").addResourceLocations("classpath:/db/migration/");
        }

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

    // 테스트에서만 등록하는 업무 API. 운영 소스에는 없음
    @RestController
    static class ProbeController {
        // API 문서 경로에 등록된 컨트롤러의 권한을 검증하는 대역이다.
        @GetMapping({"/swagger-ui.html", "/v3/api-docs", "/v3/api-docs.yaml", "/v3/api-docs/swagger-config"})
        String apiDocs() {
            return "docs";
        }

        @GetMapping("/api/probe")
        String read(@RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user) {
            return user.id();
        }
        @PostMapping("/api/probe")
        String write() { return "ok"; }
        @GetMapping("/api/auth/future")
        String future() { return "ok"; }
    }

    // 세션 없는 업무 요청은 조회·변경 모두 401, 새 세션 생성 없음
    @Test
    void unauthenticatedBusinessRequestsAreRejected() throws Exception {
        var result = mvc.perform(get("/api/probe")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED")).andReturn();
        assertNull(result.getRequest().getSession(false));
        mvc.perform(post("/api/probe").header("Origin", "http://localhost:5173"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(users);
    }

    // 문서 진입점과 설정·스키마·정적 파일은 모두 현재 관리자 세션을 요구한다.
    @Test
    void apiDocumentationRequiresAnActiveAdministrator() throws Exception {
        var admin = new AuthResponse(new AuthResponse.UserInfo(
                "7", "admin@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        ));
        for (String path : List.of("/swagger-ui.html", "/swagger-ui/V1__core_schema.sql",
                "/v3/api-docs", "/v3/api-docs.yaml", "/v3/api-docs/swagger-config")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
            when(users.currentUser(7L)).thenReturn(response(UserStatus.ACTIVE));
            var session = session();
            mvc.perform(get(path).session(session)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
            when(users.currentUser(7L)).thenReturn(admin);
            mvc.perform(get(path).session(session)).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"));
            when(users.currentUser(7L)).thenReturn(response(UserStatus.ACTIVE));
            mvc.perform(get(path).session(session)).andExpect(status().isForbidden());
        }
    }

    // 활성 계정은 통과하고 현재 사용자 정보를 요청 속성으로 전달
    @Test
    void activeUserIsAvailableToBusinessController() throws Exception {
        when(users.currentUser(7L)).thenReturn(response(UserStatus.ACTIVE));
        mvc.perform(get("/api/probe").session(session()))
                .andExpect(status().isOk()).andExpect(content().string("7"));
        mvc.perform(post("/api/probe").session(session()).header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk());
    }

    // 승인 후 같은 세션의 다음 요청에서 변경된 상태로 접근 허용
    @Test
    void approvalChangeIsReflectedWithoutRelogin() throws Exception {
        when(users.currentUser(7L)).thenReturn(response(UserStatus.PENDING)).thenReturn(response(UserStatus.ACTIVE));
        var session = session();
        String id = session.getId();
        mvc.perform(get("/api/probe").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api/probe").session(session)).andExpect(status().isOk());
        assertEquals(id, session.getId());
    }

    // 삭제·비활성 전환 시 오류 응답과 함께 기존 세션 무효화
    @Test
    void deletedOrInactiveAccountLosesSession() throws Exception {
        for (ErrorCode code : new ErrorCode[]{ErrorCode.UNAUTHENTICATED, ErrorCode.ACCOUNT_INACTIVE}) {
            doThrow(new BusinessException(code)).when(users).currentUser(7L);
            var session = session();
            mvc.perform(get("/api/probe").session(session))
                    .andExpect(status().is(code.getStatus().value())).andExpect(jsonPath("$.code").value(code.name()));
            assertTrue(session.isInvalid());
        }
    }

    // 활성 계정의 변경 요청도 Origin 누락·불일치면 차단하고 세션 유지
    @Test
    void businessWritesRequireTrustedOrigin() throws Exception {
        when(users.currentUser(7L)).thenReturn(response(UserStatus.ACTIVE));
        var session = session();
        mvc.perform(post("/api/probe").session(session)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        mvc.perform(post("/api/probe").session(session).header("Origin", "https://other.example.com"))
                .andExpect(status().isForbidden());
        assertFalse(session.isInvalid());
    }

    // 승인 대기도 인증 예외 경로인 me·로그아웃은 사용 가능
    @Test
    void pendingCanCheckStatusAndLogout() throws Exception {
        when(users.currentUser(7L)).thenReturn(response(UserStatus.PENDING));
        var session = session();
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.status").value("PENDING"));
        mvc.perform(post("/api/auth/logout").session(session).header("Origin", "http://localhost:5173"))
                .andExpect(status().isNoContent());
    }

    // 로그인 경로는 기존 세션 없이 접근 가능
    @Test
    void loginIsExcludedFromBusinessAuthentication() throws Exception {
        when(login.login(any())).thenReturn(response(UserStatus.PENDING));
        mvc.perform(post("/api/auth/test-login").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"member@example.com\",\"password\":\"test-password\"}"))
                .andExpect(status().isOk());
        verifyNoInteractions(users);
    }

    // 향후 auth 아래 경로가 추가돼도 세 예외 경로 외에는 기본 보호
    @Test
    void futureAuthEndpointIsNotAutomaticallyExempt() throws Exception {
        mvc.perform(get("/api/auth/future")).andExpect(status().isUnauthorized());
    }

    // 사용자 ID가 없거나 타입이 틀린 세션은 인증 거부 후 무효화
    @Test
    void malformedSessionIsRejected() throws Exception {
        var session = new MockHttpSession();
        session.setAttribute(AuthSession.USER_ID, "7");
        mvc.perform(get("/api/probe").session(session)).andExpect(status().isUnauthorized());
        assertTrue(session.isInvalid());
        verifyNoInteractions(users);
    }

    // 일시적인 조회 오류는 500으로 응답하고 기존 세션 유지
    @Test
    void temporaryFailureKeepsSession() throws Exception {
        when(users.currentUser(7L)).thenThrow(new IllegalStateException("DB unavailable"));
        var session = session();
        mvc.perform(get("/api/probe").session(session)).andExpect(status().isInternalServerError());
        assertFalse(session.isInvalid());
    }

    // 실제 로그인으로 만든 세션의 유휴·최대 만료를 업무 GET·POST에서도 동일하게 차단
    @Test
    void expiredBusinessSessionsRejectReadAndWriteBeforeUserLookup() throws Exception {
        when(login.login(any())).thenReturn(response(UserStatus.ACTIVE));
        for (boolean maximum : List.of(false, true)) {
            for (boolean write : List.of(false, true)) {
                when(clock.instant()).thenReturn(LOGIN_TIME);
                var loginResult = mvc.perform(post("/api/auth/test-login")
                                .header("Origin", "http://localhost:5173").contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"member@example.com\",\"password\":\"test-password\"}"))
                        .andExpect(status().isOk()).andReturn();
                var session = (MockHttpSession) loginResult.getRequest().getSession(false);
                assertNotNull(session);
                if (maximum) {
                    // 유휴는1시간이므로 최대 유지 시간만 만료되는 조건
                    session.setAttribute(AuthSession.LAST_USED_AT, LOGIN_TIME.plus(Duration.ofHours(11)));
                }
                when(clock.instant()).thenReturn(LOGIN_TIME.plus(Duration.ofHours(maximum ? 12 : 4)));
                var request = write ? post("/api/probe").header("Origin", "http://localhost:5173")
                        : get("/api/probe");
                mvc.perform(request.session(session)).andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
                assertTrue(session.isInvalid());
            }
        }
        verifyNoInteractions(users);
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
}

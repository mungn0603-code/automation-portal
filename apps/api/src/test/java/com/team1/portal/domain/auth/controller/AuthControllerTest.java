package com.team1.portal.domain.auth.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.TestLoginService;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.time.Clock;
import java.time.Instant;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AuthControllerTest {
    private final TestLoginService service = mock(TestLoginService.class);
    private MockMvc mvc;
    private final AuthUserService currentUsers = mock(AuthUserService.class);
    private final Clock clock = mock(Clock.class);
    private static final Instant LOGGED_IN = Instant.parse("2026-11-06T00:00:00Z");
    private static final String BODY = """
            {"email":"member@example.com","password":"test-password"}
            """;

    // 실제 세션 정책에 고정 Clock을 주입해 HTTP 테스트 준비
    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(LOGGED_IN);
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(service, new AuthSession(currentUsers, clock),
                        List.of("http://localhost:5173"), false))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 성공 시 기존 세션을 폐기하고 사용자 ID·로그인 시각·유휴 기준만 새 세션에 저장
    @Test
    void successReplacesSessionAndStoresIdentityAndLoginTimes() throws Exception {
        when(service.login(any())).thenReturn(response(UserStatus.ACTIVE));
        var old = new MockHttpSession();
        old.setAttribute("oldRole", "ADMIN");
        String oldId = old.getId();
        var result = mvc.perform(post("/api/auth/test-login").session(old)
                        .header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.user.id").value("7")).andReturn();
        var session = result.getRequest().getSession(false);
        assertNotNull(session);
        assertTrue(old.isInvalid());
        assertNotEquals(oldId, session.getId());
        assertEquals(7L, session.getAttribute(AuthSession.USER_ID));
        assertEquals(LOGGED_IN, session.getAttribute(AuthSession.LOGGED_IN_AT));
        assertEquals(LOGGED_IN, session.getAttribute(AuthSession.LAST_USED_AT));
        assertEquals(14400, session.getMaxInactiveInterval());
        assertNull(session.getAttribute("oldRole"));
    }

    // 승인 대기도 세션을 발급하고 PENDING 상태 응답
    @Test
    void pendingUserReceivesSessionAndPendingResponse() throws Exception {
        when(service.login(any())).thenReturn(response(UserStatus.PENDING));
        var result = mvc.perform(post("/api/auth/test-login").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.user.status").value("PENDING"))
                .andExpect(jsonPath("$.user.roles").isEmpty()).andReturn();
        assertNotNull(result.getRequest().getSession(false));
    }

    // 인증 실패 시 세션을 새로 만들거나 기존 세션을 변경하지 않음
    @Test
    void failedAuthenticationDoesNotCreateOrReplaceSession() throws Exception {
        when(service.login(any())).thenThrow(new BusinessException(ErrorCode.INVALID_CREDENTIALS));
        var old = new MockHttpSession();
        old.setAttribute("marker", "unchanged");
        mvc.perform(post("/api/auth/test-login").session(old).header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        assertFalse(old.isInvalid());
        assertEquals("unchanged", old.getAttribute("marker"));
        var result = mvc.perform(post("/api/auth/test-login").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized()).andReturn();
        assertNull(result.getRequest().getSession(false));
    }

    // Origin 누락·불일치는 인증 서비스 호출 전에 거부
    @Test
    void missingOrUntrustedOriginIsRejected() throws Exception {
        mvc.perform(post("/api/auth/test-login").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        mvc.perform(post("/api/auth/test-login").header("Origin", "https://other.example.com")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    // JSON이 아닌 로그인 요청은 415로 거부
    @Test
    void nonJsonIsRejected() throws Exception {
        mvc.perform(post("/api/auth/test-login").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).content("email=test"))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(service);
    }

    // 이메일·비밀번호 검증 실패 시 인증 호출·세션 생성 없음
    @Test
    void invalidBodyDoesNotCreateSession() throws Exception {
        var result = mvc.perform(post("/api/auth/test-login").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"email\":\"invalid\",\"password\":\"\"}"))
                .andExpect(status().isBadRequest()).andReturn();
        assertNull(result.getRequest().getSession(false));
        verifyNoInteractions(service);
    }

    // 시험 모드 비활성 오류는 404로 반환하고 세션 발급 없음
    @Test
    void disabledTestLoginReturns404() throws Exception {
        when(service.login(any())).thenThrow(new BusinessException(ErrorCode.TEST_LOGIN_DISABLED));
        var result = mvc.perform(post("/api/auth/test-login").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEST_LOGIN_DISABLED"))
                .andReturn();
        assertNull(result.getRequest().getSession(false));
    }

    // 세션 없는 me는 401을 반환하고 새 세션을 만들지 않음
    @Test
    void meWithoutSessionIsUnauthorized() throws Exception {
        var result = mvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andReturn();
        assertNull(result.getRequest().getSession(false));
        verifyNoInteractions(currentUsers);
    }

    // 같은 세션으로 me 재호출 시 현재 승인 상태를 응답에 반영
    @Test
    void meKeepsSessionAndReflectsApprovalChange() throws Exception {
        var session = new MockHttpSession();
        session.setAttribute(AuthSession.USER_ID, 7L);
        session.setAttribute(AuthSession.LOGGED_IN_AT, LOGGED_IN);
        session.setAttribute(AuthSession.LAST_USED_AT, LOGGED_IN);
        String id = session.getId();
        when(currentUsers.currentUser(7L)).thenReturn(response(UserStatus.PENDING))
                .thenReturn(response(UserStatus.ACTIVE));
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.status").value("PENDING"));
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.user.status").value("ACTIVE"));
        assertEquals(id, session.getId());
    }

    // 삭제·비활성 계정의 me는 오류를 반환하고 세션 무효화
    @Test
    void deletedOrInactiveUserInvalidatesSession() throws Exception {
        for (ErrorCode code : new ErrorCode[]{ErrorCode.UNAUTHENTICATED, ErrorCode.ACCOUNT_INACTIVE}) {
            var session = new MockHttpSession();
            session.setAttribute(AuthSession.USER_ID, 7L);
            session.setAttribute(AuthSession.LOGGED_IN_AT, LOGGED_IN);
            session.setAttribute(AuthSession.LAST_USED_AT, LOGGED_IN);
            doThrow(new BusinessException(code)).when(currentUsers).currentUser(7L);
            mvc.perform(get("/api/auth/me").session(session)).andExpect(status().is(code.getStatus().value()))
                    .andExpect(jsonPath("$.code").value(code.name()));
            assertTrue(session.isInvalid());
        }
    }

    // 일시적인 DB 조회 오류는 세션을 유지
    @Test
    void unexpectedReadFailureKeepsSession() throws Exception {
        var session = new MockHttpSession();
        session.setAttribute(AuthSession.USER_ID, 7L);
        session.setAttribute(AuthSession.LOGGED_IN_AT, LOGGED_IN);
        session.setAttribute(AuthSession.LAST_USED_AT, LOGGED_IN);
        when(currentUsers.currentUser(7L)).thenThrow(new IllegalStateException("DB unavailable"));
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isInternalServerError());
        assertFalse(session.isInvalid());
    }

    // 로그아웃은 기존 세션을 무효화하고 같은 Path로 쿠키 만료
    @Test
    void logoutInvalidatesSessionAndExpiresCookie() throws Exception {
        var session = new MockHttpSession();
        session.setAttribute(AuthSession.USER_ID, 7L);
        session.setAttribute(AuthSession.LOGGED_IN_AT, LOGGED_IN);
        session.setAttribute(AuthSession.LAST_USED_AT, LOGGED_IN);
        var result = mvc.perform(post("/api/auth/logout").session(session)
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isNoContent()).andExpect(content().string(""))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn();
        assertTrue(session.isInvalid());
        String cookie = result.getResponse().getHeader("Set-Cookie");
        assertNotNull(cookie);
        assertTrue(cookie.contains("JSESSIONID="));
        assertTrue(cookie.contains("Path=/"));
        assertTrue(cookie.contains("Max-Age=0"));
        assertTrue(cookie.contains("HttpOnly"));
        assertFalse(cookie.contains("Domain="));
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
    }

    // 세션 없이 로그아웃을 반복해도 204를 반환하고 새 세션 생성 없음
    @Test
    void logoutWithoutSessionIsIdempotent() throws Exception {
        for (int i = 0; i < 2; i++) {
            var result = mvc.perform(post("/api/auth/logout").header("Origin", "http://localhost:5173"))
                    .andExpect(status().isNoContent()).andReturn();
            assertNull(result.getRequest().getSession(false));
        }
    }

    // Origin이 허용되지 않은 로그아웃은 기존 세션 유지
    @Test
    void logoutRejectsUntrustedOrigin() throws Exception {
        var session = new MockHttpSession();
        mvc.perform(post("/api/auth/logout").session(session))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        assertFalse(session.isInvalid());
    }

    // 실제 로그인·me 요청을 반복해 유휴 갱신과 정확한 로그인12시간 만료를 검증
    @Test
    void meRefreshesIdleExpiryWithoutExtendingLoginLifetime() throws Exception {
        when(service.login(any())).thenReturn(response(UserStatus.ACTIVE));
        when(currentUsers.currentUser(7L)).thenReturn(response(UserStatus.ACTIVE));
        var session = loginSession();
        for (var elapsed : List.of(Duration.ofHours(4).minusNanos(1), Duration.ofHours(7),
                Duration.ofHours(10), Duration.ofHours(12).minusNanos(1))) {
            var now = LOGGED_IN.plus(elapsed);
            when(clock.instant()).thenReturn(now);
            mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk());
            assertEquals(LOGGED_IN, session.getAttribute(AuthSession.LOGGED_IN_AT));
            assertEquals(now, session.getAttribute(AuthSession.LAST_USED_AT));
        }
        clearInvocations(currentUsers);
        when(clock.instant()).thenReturn(LOGGED_IN.plus(Duration.ofHours(12)));
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        assertTrue(session.isInvalid());
        verifyNoInteractions(currentUsers);
    }

    // 유휴 4시간 직전은 허용하고 정확히4시간과 이후는 DB 조회 없이 만료
    @Test
    void idleTimeoutRejectsAtBoundaryBeforeLoadingUser() throws Exception {
        when(service.login(any())).thenReturn(response(UserStatus.ACTIVE));
        when(currentUsers.currentUser(7L)).thenReturn(response(UserStatus.ACTIVE));
        for (var elapsed : List.of(Duration.ofHours(4).minusNanos(1), Duration.ofHours(4),
                Duration.ofHours(4).plusNanos(1))) {
            when(clock.instant()).thenReturn(LOGGED_IN);
            var session = loginSession();
            clearInvocations(currentUsers);
            when(clock.instant()).thenReturn(LOGGED_IN.plus(elapsed));
            if (elapsed.compareTo(Duration.ofHours(4)) < 0) {
                mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk());
                assertFalse(session.isInvalid());
                verify(currentUsers).currentUser(7L);
            } else {
                mvc.perform(get("/api/auth/me").session(session))
                        .andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
                assertTrue(session.isInvalid());
                verifyNoInteractions(currentUsers);
            }
        }
    }

    // 시간 정보 누락·타입 오류는 세션을 폐기하고 재로그인은 새 시간 기준을 발급
    @Test
    void malformedTimingIsRejectedAndReloginStartsNewLifetime() throws Exception {
        when(service.login(any())).thenReturn(response(UserStatus.ACTIVE));
        for (var attribute : List.of(AuthSession.LOGGED_IN_AT, AuthSession.LAST_USED_AT)) {
            for (boolean missing : List.of(true, false)) {
                var session = loginSession();
                if (missing) {
                    session.removeAttribute(attribute);
                } else {
                    session.setAttribute(attribute, "invalid");
                }
                mvc.perform(get("/api/auth/me").session(session))
                        .andExpect(status().isUnauthorized())
                        .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
                assertTrue(session.isInvalid());
            }
        }
        verifyNoInteractions(currentUsers);
        var previous = loginSession();
        var nextLogin = LOGGED_IN.plus(Duration.ofHours(13));
        when(clock.instant()).thenReturn(nextLogin);
        var result = mvc.perform(post("/api/auth/test-login").session(previous)
                        .header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andReturn();
        var next = result.getRequest().getSession(false);
        assertNotNull(next);
        assertTrue(previous.isInvalid());
        assertNotEquals(previous.getId(), next.getId());
        assertEquals(nextLogin, next.getAttribute(AuthSession.LOGGED_IN_AT));
        assertEquals(nextLogin, next.getAttribute(AuthSession.LAST_USED_AT));
    }

    // 세션의 시작 시각도 실제 로그인 API로 준비
    private MockHttpSession loginSession() throws Exception {
        var result = mvc.perform(post("/api/auth/test-login").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    // 인증 응답의 활성·승인 대기 상태만 시험별로 지정
    private AuthResponse response(UserStatus status) {
        return new AuthResponse(new AuthResponse.UserInfo("7", "member@example.com", "사용자", status,
                null, List.of(), List.of()));
    }
}

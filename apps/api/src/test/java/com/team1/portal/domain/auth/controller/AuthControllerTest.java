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
    private static final String BODY = """
            {"email":"member@example.com","password":"test-password"}
            """;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(service, new AuthSession(currentUsers), List.of("http://localhost:5173"), false))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 성공 시 기존 세션을 폐기하고 사용자 ID만 새 세션에 저장
    @Test
    void successReplacesSessionAndStoresOnlyUserId() throws Exception {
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
        when(currentUsers.currentUser(7L)).thenThrow(new IllegalStateException("DB unavailable"));
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isInternalServerError());
        assertFalse(session.isInvalid());
    }

    // 로그아웃은 기존 세션을 무효화하고 같은 Path로 쿠키 만료
    @Test
    void logoutInvalidatesSessionAndExpiresCookie() throws Exception {
        var session = new MockHttpSession();
        session.setAttribute(AuthSession.USER_ID, 7L);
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

    private AuthResponse response(UserStatus status) {
        return new AuthResponse(new AuthResponse.UserInfo("7", "member@example.com", "사용자", status,
                null, List.of(), List.of()));
    }
}

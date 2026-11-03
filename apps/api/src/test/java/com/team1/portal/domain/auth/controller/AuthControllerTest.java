package com.team1.portal.domain.auth.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.TestLoginService;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AuthControllerTest {
    private final TestLoginService service = mock(TestLoginService.class);
    private MockMvc mvc;
    private static final String BODY = """
            {"email":"member@example.com","password":"test-password"}
            """;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(service, List.of("http://localhost:5173")))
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
        assertEquals(7L, session.getAttribute(AuthController.SESSION_USER_ID));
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

    private AuthResponse response(UserStatus status) {
        return new AuthResponse(new AuthResponse.UserInfo("7", "member@example.com", "사용자", status,
                null, List.of(), List.of()));
    }
}

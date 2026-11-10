package com.team1.portal.acceptance.custom.access;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.template.controller.TaskTemplateController;
import com.team1.portal.domain.template.service.TaskTemplateService;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CustomTaskTemplateControllerTest {

    private final TaskTemplateService service = mock(TaskTemplateService.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var user = new AuthResponse.UserInfo("3", "test@example.com", "관리자", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        when(session.currentUser(any())).thenReturn(new AuthResponse(user));
        mvc = MockMvcBuilders.standaloneSetup(new TaskTemplateController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // T023: 승인 대기 계정은 목록을 조회할 수 없음
    // 승인 대기 계정이 업무 API 호출 - 거부 (업무 화면 접근 불가)
    @Test
    void T023_pendingAccountIsRejected() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(new AuthResponse.UserInfo(
                "3", "test@example.com", "대기", UserStatus.PENDING, null, List.of(), List.of())));
        mvc.perform(get("/api/admin/templates").param("businessId", "1"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("APPROVAL_REQUIRED"));
        verifyNoInteractions(service);
    }
}

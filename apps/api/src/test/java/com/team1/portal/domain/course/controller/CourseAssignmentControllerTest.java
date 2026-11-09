package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.course.dto.CourseAssignmentResponse;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.service.CourseAssignmentService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CourseAssignmentControllerTest {
    private final CourseAssignmentService service = mock(CourseAssignmentService.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 인증 인터셉터와 공통 오류 응답을 포함한 조회 경로 준비
    @BeforeEach
    void setUp() {
        var admin = new AuthResponse.UserInfo("1", "admin@example.com", "관리자", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        when(session.currentUser(any())).thenReturn(new AuthResponse(admin));
        mvc = MockMvcBuilders.standaloneSetup(new CourseAssignmentController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 문자열 ID·과정 버전·현재 비활성 담당자와 권한을 최소 응답으로 반환
    @Test
    void returnsAssignmentContextWithoutAdminOnlyCourseFields() throws Exception {
        var group = new CourseResponse.AreaAssignees("1", List.of("4"),
                List.of(new CourseResponse.AssigneeInfo("4", "비활성 담당자", UserStatus.INACTIVE)));
        when(service.context(any(), eq("21"))).thenReturn(new CourseAssignmentResponse(
                new CourseAssignmentResponse.CourseInfo("21", "1", "2", 5, false, List.of(group)),
                new CourseAssignmentResponse.Permissions(true, false)));
        mvc.perform(get("/api/courses/21/assignment-context"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.course.id").value("21"))
                .andExpect(jsonPath("$.course.version").value(5))
                .andExpect(jsonPath("$.course.assignees[0].userIds[0]").value("4"))
                .andExpect(jsonPath("$.course.assignees[0].users[0].status").value("INACTIVE"))
                .andExpect(jsonPath("$.permissions.canReplaceAssignments").value(true))
                .andExpect(jsonPath("$.course.externalKey").doesNotExist())
                .andExpect(jsonPath("$.course.capacity").doesNotExist());
    }

    // 미인증·부분 권한·없는 과정·보관 상태는 공통 오류로 반환
    @Test
    void preservesAuthenticationAndPolicyErrorStatuses() throws Exception {
        for (var error : List.of(ErrorCode.ACCESS_DENIED, ErrorCode.NOT_FOUND, ErrorCode.CONFLICT)) {
            doThrow(new BusinessException(error)).when(service).context(any(), eq("21"));
            mvc.perform(get("/api/courses/21/assignment-context"))
                    .andExpect(status().is(error.getStatus().value())).andExpect(jsonPath("$.code").value(error.name()));
        }
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/courses/21/assignment-context")).andExpect(status().isUnauthorized());
    }
}

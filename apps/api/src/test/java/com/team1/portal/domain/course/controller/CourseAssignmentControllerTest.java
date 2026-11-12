package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.course.dto.CourseAssignmentResponse;
import com.team1.portal.domain.course.dto.CourseResponse;
import org.springframework.http.MediaType;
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
        var group = new CourseResponse.AreaAssignees("1", "영역 1", List.of("4"),
                List.of(new CourseResponse.AssigneeInfo("4", "비활성 담당자", "inactive@example.com", UserStatus.INACTIVE)));
        when(service.context(any(), eq("21"))).thenReturn(new CourseAssignmentResponse(
                new CourseAssignmentResponse.CourseInfo("21", "1", "2", "조직 2", 5, false, List.of(group)),
                new CourseAssignmentResponse.Permissions(true, false)));
        mvc.perform(get("/api/courses/21/assignment-context"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.course.id").value("21"))
                .andExpect(jsonPath("$.course.version").value(5))
                .andExpect(jsonPath("$.course.orgUnitName").value("조직 2"))
                .andExpect(jsonPath("$.course.assignees[0].areaName").value("영역 1"))
                .andExpect(jsonPath("$.course.assignees[0].users[0].email").value("inactive@example.com"))
                .andExpect(jsonPath("$.course.assignees[0].userIds[0]").value("4"))
                .andExpect(jsonPath("$.course.assignees[0].users[0].status").value("INACTIVE"))
                .andExpect(jsonPath("$.permissions.canReplaceAssignments").value(true))
                .andExpect(jsonPath("$.course.externalKey").doesNotExist())
                .andExpect(jsonPath("$.course.capacity").doesNotExist());
    }

    // 전체 배정·버전은 필수이며 null 원소·잘못된 ID·다른 변경 필드는 바인딩 단계에서 거부
    @Test
    void validatesReplacementRequestShape() throws Exception {
        for (String body : List.of("{}", "{\"version\":-1,\"assignees\":[]}",
                "{\"version\":0,\"assignees\":null}", "{\"version\":0,\"assignees\":[null]}",
                "{\"version\":0,\"assignees\":[{\"areaId\":\"1\",\"userIds\":null}]}",
                "{\"version\":0,\"assignees\":[{\"areaId\":\"0\",\"userIds\":[]}]}",
                "{\"version\":0,\"assignees\":[],\"orgUnitId\":\"2\"}")) {
            mvc.perform(put("/api/admin/courses/21/assignees").header("Origin", "http://localhost:5173")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        verifyNoInteractions(service);
        mvc.perform(put("/api/admin/courses/21/assignees").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"assignees\":[]}"))
                .andExpect(status().isOk());
        verify(service).replace(any(), eq("21"), argThat(request -> request.assignees().isEmpty()));
    }

    // 종료 예외는 필수 사유를 검증하고 정상 사유만 공백 제거해 전달
    @Test
    void validatesEndedReplacementReason() throws Exception {
        for (String body : List.of("{\"version\":0,\"assignees\":[]}",
                "{\"version\":0,\"assignees\":[],\"reason\":\"   \"}",
                "{\"version\":0,\"assignees\":[],\"reason\":\"" + "가".repeat(1001) + "\"}")) {
            mvc.perform(put("/api/admin/courses/21/ended-assignees").header("Origin", "http://localhost:5173")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
        mvc.perform(put("/api/admin/courses/21/ended-assignees").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"assignees\":[],\"reason\":\"  인계  \"}"))
                .andExpect(status().isOk());
        verify(service).replaceEnded(any(), eq("21"), argThat(request -> "인계".equals(request.reason())));
    }

    // 배정 PUT도 변경 Origin을 검사하고 저장 충돌은 공통409로 반환
    @Test
    void checksWriteOriginAndConflictStatus() throws Exception {
        mvc.perform(put("/api/admin/courses/21/assignees").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"assignees\":[]}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
        when(service.replace(any(), eq("21"), any())).thenThrow(new BusinessException(ErrorCode.CONFLICT));
        mvc.perform(put("/api/admin/courses/21/assignees").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"assignees\":[]}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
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

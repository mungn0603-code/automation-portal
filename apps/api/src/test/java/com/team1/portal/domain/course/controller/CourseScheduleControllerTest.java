package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.course.dto.CourseScheduleResponse;
import com.team1.portal.domain.course.service.CourseScheduleService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CourseScheduleControllerTest {
    private final CourseScheduleService service = mock(CourseScheduleService.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 인증·Origin 검사와 실제 JSON 바인딩·Bean Validation을 포함한 HTTP 시험 준비
    @BeforeEach
    void setUp() {
        var admin = new AuthResponse.UserInfo("1", "admin@example.com", "관리자", UserStatus.ACTIVE, null,
                List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        when(session.currentUser(any())).thenReturn(new AuthResponse(admin));
        mvc = MockMvcBuilders.standaloneSetup(new CourseScheduleController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 일정 조회 응답은 문자열 ID와 날짜·권한만 포함하고 공동 담당 목록을 노출하지 않음
    @Test
    void returnsMinimalScheduleContext() throws Exception {
        when(service.context(any(), eq("21"))).thenReturn(new CourseScheduleResponse(
                new CourseScheduleResponse.CourseInfo("21", "과정", "1", "2", LocalDate.of(2027, 1, 1),
                        LocalDate.of(2027, 3, 31), 0, false), new CourseScheduleResponse.Permissions(true, false)));
        mvc.perform(get("/api/courses/21/schedule-context"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.course.id").value("21"))
                .andExpect(jsonPath("$.course.startDate").value("2027-01-01"))
                .andExpect(jsonPath("$.course.assignees").doesNotExist())
                .andExpect(jsonPath("$.permissions.canEditSchedule").value(true));
    }

    // 날짜 생략은 허용하지만 명시적 null·잘못된 형식·다른 변경 필드·누락 버전은 거부
    @Test
    void rejectsInvalidPatchBindingsBeforeService() throws Exception {
        for (String body : List.of("{\"endDate\":\"2027-03-31\"}",
                "{\"version\":-1,\"endDate\":\"2027-03-31\"}", "{\"version\":0,\"startDate\":null}",
                "{\"version\":0,\"endDate\":null}", "{\"version\":0,\"endDate\":\"2027-3-31\"}",
                "{\"version\":0,\"endDate\":\"2027-03-31\",\"name\":\"다른 변경\"}")) {
            mvc.perform(patch("/api/courses/21/schedule").header("Origin", "http://localhost:5173")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        verifyNoInteractions(service);
    }

    // 종료일만 보낸 PATCH는 시작일을 임의로 채우지 않고 서비스에 전달
    @Test
    void preservesOmittedDateInPatch() throws Exception {
        mvc.perform(patch("/api/courses/21/schedule").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"endDate\":\"2027-03-31\"}"))
                .andExpect(status().isOk());
        verify(service).update(any(), eq("21"), argThat(request -> request.getStartDate() == null
                && "2027-03-31".equals(request.getEndDate()) && request.getVersion() == 0));
    }

    // 관리자 정정은 사유·종료일·버전을 필수로 받으며 다른 과정 필드는 거부
    @Test
    void validatesCorrectionReasonAndAllowedFields() throws Exception {
        for (String body : List.of("{}", "{\"version\":0,\"endDate\":\"2027-03-31\",\"reason\":\"   \"}",
                "{\"version\":0,\"endDate\":\"2027-03-31\",\"reason\":\"사유\",\"startDate\":\"2027-01-01\"}",
                "{\"version\":0,\"endDate\":\"2027-03-31\",\"reason\":\"" + "가".repeat(1001) + "\"}")) {
            mvc.perform(post("/api/admin/courses/21/end-date-corrections").header("Origin", "http://localhost:5173")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        verifyNoInteractions(service);
        mvc.perform(post("/api/admin/courses/21/end-date-corrections").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"endDate\":\"2027-03-31\",\"reason\":\"  정정  \"}"))
                .andExpect(status().isOk());
        verify(service).correctEndDate(any(), eq("21"), argThat(request -> "정정".equals(request.reason())));
    }

    // 일정 이력의 기본·명시 페이지를 전달하며 형식이 틀린 페이지는 400
    @Test
    void bindsHistoryPagination() throws Exception {
        mvc.perform(get("/api/courses/21/schedule-changes")).andExpect(status().isOk());
        verify(service).changes(any(), eq("21"), eq(0), eq(20));
        mvc.perform(get("/api/courses/21/schedule-changes").param("page", "2").param("size", "5"))
                .andExpect(status().isOk());
        verify(service).changes(any(), eq("21"), eq(2), eq(5));
        mvc.perform(get("/api/courses/21/schedule-changes").param("page", "bad"))
                .andExpect(status().isBadRequest());
    }

    // 변경 요청 Origin·세션을 검사하고 서비스의 상태 충돌은 409 그대로 반환
    @Test
    void enforcesOriginSessionAndConflictResponses() throws Exception {
        mvc.perform(patch("/api/courses/21/schedule").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"endDate\":\"2027-03-31\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
        when(service.update(any(), eq("21"), any())).thenThrow(new BusinessException(ErrorCode.CONFLICT));
        mvc.perform(patch("/api/courses/21/schedule").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"endDate\":\"2027-03-31\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/courses/21/schedule-context")).andExpect(status().isUnauthorized());
    }
}

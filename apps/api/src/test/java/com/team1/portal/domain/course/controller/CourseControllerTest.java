package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.course.dto.CourseListFilter;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.course.service.CourseService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CourseControllerTest {
    private final CourseService service = mock(CourseService.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;
    private static final String BODY = """
            {"businessId":"1","externalKey":"C1","orgUnitId":"2","name":"과정",
             "startDate":"2027-01-31","endDate":"2027-03-31","assignees":[]}
            """;

    // 실제 인증 인터셉터와 공통 오류 처리기를 포함한 HTTP 계약 시험 준비
    @BeforeEach
    void setUp() {
        var user = new AuthResponse.UserInfo("1", "admin@example.com", "관리자", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        when(session.currentUser(any())).thenReturn(new AuthResponse(user));
        mvc = MockMvcBuilders.standaloneSetup(new CourseController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 비로그인 조회와 출처 없는 변경 요청은 서비스 호출 전에 거부
    @Test
    void rejectsMissingSessionAndOrigin() throws Exception {
        mvc.perform(post("/api/admin/courses").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/admin/courses").param("businessId", "1"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    // 등록 성공 시 문자열 ID·생성 건수·상세 Location 반환
    @Test
    void returnsCreatedResourceAndTaskCount() throws Exception {
        var info = new CourseResponse.CourseInfo("21", "1", "C1", "2", "조직 2", "과정",
                LocalDate.of(2027, 1, 31), LocalDate.of(2027, 3, 31), null,
                LengthType.SHORT, 1, 0, null, false,
                List.of(new CourseResponse.AreaAssignees(
                        "1", "영역 1", List.of("3"),
                        List.of(new CourseResponse.AssigneeInfo("3", "담당자 A", "a@example.com", UserStatus.INACTIVE))
                )));
        when(service.create(any(), any())).thenReturn(new CourseResponse.Created(info, 4));
        mvc.perform(post("/api/admin/courses").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated()).andExpect(header().string("Location", "/api/admin/courses/21"))
                .andExpect(jsonPath("$.course.id").value("21"))
                .andExpect(jsonPath("$.course.lengthType").value("SHORT"))
                .andExpect(jsonPath("$.course.isReadOnly").value(false))
                .andExpect(jsonPath("$.course.orgUnitName").value("조직 2"))
                .andExpect(jsonPath("$.course.assignees[0].areaName").value("영역 1"))
                .andExpect(jsonPath("$.course.assignees[0].users[0].email").value("a@example.com"))
                .andExpect(jsonPath("$.course.assignees[0].userIds[0]").value("3"))
                .andExpect(jsonPath("$.course.assignees[0].users[0].name").value("담당자 A"))
                .andExpect(jsonPath("$.course.assignees[0].users[0].status").value("INACTIVE"))
                .andExpect(jsonPath("$.generatedTaskCount").value(4));
    }

    // 정원 생략과 명시적 null을 구분하고 이름 공백을 제거해 PATCH 서비스에 전달
    @Test
    void bindsNameAndCapacityPatchPresence() throws Exception {
        mvc.perform(patch("/api/admin/courses/21").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"name\":\"  새 이름  \"}"))
                .andExpect(status().isOk());
        verify(service).update(any(), eq("21"), argThat(request -> "새 이름".equals(request.getName())
                && !request.hasCapacity()));
        mvc.perform(patch("/api/admin/courses/21").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"capacity\":null}"))
                .andExpect(status().isOk());
        verify(service).update(any(), eq("21"), argThat(request -> request.getName() == null
                && request.hasCapacity() && request.getCapacity() == null));
    }

    // 잘못된 이름·정원·버전과 일정 등 미지원 필드는 바인딩 단계에서 400
    @Test
    void rejectsInvalidDetailsPatch() throws Exception {
        for (String body : List.of("{\"name\":\"과정\"}", "{\"version\":-1,\"capacity\":0}",
                "{\"version\":0,\"name\":null}", "{\"version\":0,\"name\":\"   \"}",
                "{\"version\":0,\"name\":\"" + "가".repeat(256) + "\"}",
                "{\"version\":0,\"capacity\":-1}", "{\"version\":0,\"capacity\":2147483648}",
                "{\"version\":0,\"startDate\":\"2027-01-01\"}", "{\"version\":0,\"capacityProvided\":true}")) {
            mvc.perform(patch("/api/admin/courses/21").header("Origin", "http://localhost:5173")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        verifyNoInteractions(service);
    }

    // 이름·정원 PATCH도 Origin을 검사하고 현재 상태 충돌은 공통409로 반환
    @Test
    void protectsDetailsPatchAndPreservesConflictStatus() throws Exception {
        mvc.perform(patch("/api/admin/courses/21").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"capacity\":0}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
        when(service.update(any(), eq("21"), any())).thenThrow(new BusinessException(ErrorCode.CONFLICT));
        mvc.perform(patch("/api/admin/courses/21").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"capacity\":0}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
    }

    // 필수 날짜·정원·중첩 배정의 형식 오류는 HTTP 400
    @Test
    void rejectsMalformedInputBeforeService() throws Exception {
        for (String body : List.of(
                BODY.replace("2027-01-31", "2027-02-30"),
                BODY.replace("\"startDate\":\"2027-01-31\",", ""),
                BODY.replace("\"assignees\":[]", "\"capacity\":-1"),
                BODY.replace("\"assignees\":[]", "\"assignees\":[null]"),
                BODY.replace("\"assignees\":[]", "\"assignees\":[{\"areaId\":\"1\",\"userIds\":[\"abc\"]}]"))) {
            mvc.perform(post("/api/admin/courses").header("Origin", "http://localhost:5173")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        verifyNoInteractions(service);
    }

    // 보관 목록도 기존 검색·페이지 조건을 그대로 전달한다.
    @Test
    void passesArchivedStateWithExistingFilters() throws Exception {
        mvc.perform(get("/api/admin/courses").param("businessId", "1")
                        .param("state", "archived").param("q", "교육").param("page", "2").param("size", "1"))
                .andExpect(status().isOk());
        verify(service).list(any(), eq("1"), eq(2), eq(1),
                eq(new CourseListFilter("교육", null, null, null, null, null)), eq("archived"));
    }

    // 보관 상태·진행 상태·배정 불리언의 잘못된 값은 서비스 호출 전에 필드 오류로 거부한다.
    @ParameterizedTest
    @CsvSource({"state,all", "progressStatus,INVALID", "needsAssignmentReview,INVALID"})
    void rejectsUnsupportedFilters(String field, String value) throws Exception {
        mvc.perform(get("/api/admin/courses").param("businessId", "1").param(field, value))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value(field));
        verifyNoInteractions(service);
    }

    // 권한 거부·중복·대상 없음을 공통 403·409·404로 반환
    @Test
    void preservesCommonErrorCodes() throws Exception {
        var httpSession = new org.springframework.mock.web.MockHttpSession();
        when(service.create(any(), any())).thenThrow(new BusinessException(ErrorCode.CONFLICT));
        mvc.perform(post("/api/admin/courses").session(httpSession).header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        when(service.detail(any(), eq("21"))).thenThrow(new BusinessException(ErrorCode.NOT_FOUND));
        mvc.perform(get("/api/admin/courses/21").session(httpSession)).andExpect(status().isNotFound());
        when(service.list(any(), eq("1"), eq(0), eq(20), eq(new CourseListFilter(
                "교육", "2", CourseListFilter.ProgressStatus.ONGOING, null, false, true
        )), eq("active"))).thenThrow(new BusinessException(ErrorCode.ACCESS_DENIED));
        mvc.perform(get("/api/admin/courses").session(httpSession).param("businessId", "1")
                        .param("q", "교육").param("orgUnitId", "2").param("progressStatus", "ONGOING")
                        .param("hasInactiveAssignee", "false").param("needsAssignmentReview", "true"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        org.junit.jupiter.api.Assertions.assertFalse(httpSession.isInvalid());
    }
}

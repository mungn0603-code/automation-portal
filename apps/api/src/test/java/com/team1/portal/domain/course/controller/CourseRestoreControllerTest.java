package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.course.service.CourseRestoreService;
import com.team1.portal.domain.course.service.CourseService;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.*;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CourseRestoreControllerTest {
    private final CourseRepository courses = mock(CourseRepository.class);
    private final TemplateManagementLock locks = mock(TemplateManagementLock.class);
    private final TaskRecalculationService recalculation = mock(TaskRecalculationService.class);
    private final CourseService reads = mock(CourseService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final Instant now = Instant.parse("2026-11-18T00:00:00Z");
    private Course course;
    private MockMvc mvc;

    // 실제 복원 서비스와 인증을 연결하고 종료·폐쇄 조직의 보관 과정도 준비한다.
    @BeforeEach
    void setUp() {
        var business = new Business("사업", 0, true);
        var organization = new OrgUnit("조직", 0, true, true);
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(organization, "id", 2L);
        course = new Course(business, organization, new CreateCourseRequest(
                "1", "RESTORE-7", "2", "복원 대상", LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 2, 1), null, List.of()));
        ReflectionTestUtils.setField(course, "id", 7L);
        course.archive(now.minusSeconds(10));
        when(courses.findLockedById(7L)).thenReturn(Optional.of(course));
        when(users.getReferenceById(1L)).thenReturn(new User("admin@example.com", "관리자", UserStatus.ACTIVE, null));
        when(session.currentUser(any())).thenReturn(current(UserRoleType.ADMIN, UserStatus.ACTIVE));
        when(recalculation.recalculateRestoredCourse(7L))
                .thenReturn(new TaskRecalculationService.Result(1, 1, 0, 0, 1, 0));
        when(reads.detail(any(), eq("7"))).thenAnswer(call -> new CourseResponse(
                CourseResponse.CourseInfo.from(course, List.of(), LocalDate.of(2026, 11, 18))));
        var service = new CourseRestoreService(locks, courses, recalculation, reads, users, audits,
                JsonMapper.builder().build(), Clock.fixed(now, ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new CourseRestoreController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 규칙→과정 잠금 뒤 해제·재계산·저장·감사 순서를 지키며 종료 제한은 유지한다.
    @Test
    void restoresWithCurrentRulesAndAuditsTheChange() throws Exception {
        mvc.perform(post("/api/admin/courses/7/restore").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.course.archivedAt").doesNotExist())
                .andExpect(jsonPath("$.course.isReadOnly").value(true))
                .andExpect(jsonPath("$.recalculation.updatedTaskCount").value(1));
        assertNull(course.getDeletedAt());
        var order = inOrder(locks, courses, recalculation, reads, audits);
        order.verify(locks).forGeneration();
        order.verify(courses).findLockedById(7L);
        order.verify(recalculation).recalculateRestoredCourse(7L);
        order.verify(courses).flush();
        order.verify(reads).detail(any(), eq("7"));
        var saved = ArgumentCaptor.forClass(AuditLog.class);
        order.verify(audits).saveAndFlush(saved.capture());
        assertEquals("COURSE_RESTORE", saved.getValue().getAction());
        assertEquals(now, saved.getValue().getCreatedAt());
        assertTrue(saved.getValue().getBeforeData().contains("archivedAt"));
        assertTrue(saved.getValue().getAfterData().contains("ADMIN"));
    }

    // 버전 충돌·미보관·비활성 소속은 해제·재계산 전에 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"STALE", "ACTIVE", "BUSINESS_INACTIVE", "ORG_INACTIVE"})
    void rejectsConflictingStateWithoutMutation(String kind) throws Exception {
        if (kind.equals("ACTIVE")) {
            course.restore();
        }
        if (kind.equals("BUSINESS_INACTIVE")) {
            ReflectionTestUtils.setField(course.getBusiness(), "active", false);
        }
        if (kind.equals("ORG_INACTIVE")) {
            ReflectionTestUtils.setField(course.getOrgUnit(), "active", false);
        }
        var before = course.getDeletedAt();
        mvc.perform(post("/api/admin/courses/7/restore").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(kind.equals("STALE") ? "{\"version\":1}" : "{\"version\":0}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        assertEquals(before, course.getDeletedAt());
        verifyNoInteractions(recalculation, reads, audits);
    }

    // 복원 입력은 필수 0 이상 버전만 허용하고 다른 필드는 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"version\":null}", "{\"version\":-1}", "{\"version\":0,\"name\":\"변경\"}"})
    void rejectsInvalidBodyBeforeLocks(String body) throws Exception {
        mvc.perform(post("/api/admin/courses/7/restore").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(locks, courses, recalculation, audits);
    }

    // 비관리자·대기·비활성 계정은 잠금이나 과정 조회 전에 차단한다.
    @ParameterizedTest
    @CsvSource({"LEADER,ACTIVE", "ASSIGNEE,ACTIVE", "VIEWER,ACTIVE", "ADMIN,PENDING", "ADMIN,INACTIVE"})
    void rejectsUnauthorizedRestore(UserRoleType role, UserStatus status) throws Exception {
        when(session.currentUser(any())).thenReturn(current(role, status));
        mvc.perform(post("/api/admin/courses/7/restore").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(locks, courses, recalculation, audits);
    }

    // 실제 삭제된 과정은 404이며 출처 없는 변경·미인증 요청도 공통 인증을 적용한다.
    @Test
    void preservesMissingCourseAndAuthenticationErrors() throws Exception {
        when(courses.findLockedById(7L)).thenReturn(Optional.empty());
        mvc.perform(post("/api/admin/courses/7/restore").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isNotFound());
        clearInvocations(locks, courses);
        mvc.perform(post("/api/admin/courses/7/restore").contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isForbidden());
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(post("/api/admin/courses/7/restore").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(locks, courses, recalculation, audits);
    }

    // 역할과 계정 상태만 달리한 현재 인증 사용자를 만든다.
    private AuthResponse current(UserRoleType role, UserStatus status) {
        return new AuthResponse(new AuthResponse.UserInfo("1", "admin@example.com", "관리자", status,
                null, List.of(), List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null))));
    }
}

package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseLifecycleRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.course.service.CourseLifecycleService;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.*;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CourseLifecycleControllerTest {
    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseLifecycleRepository lifecycle = mock(CourseLifecycleRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Instant now = Instant.parse("2026-11-18T00:00:00Z");
    private Course course;
    private MockMvc mvc;

    // 실제 삭제 서비스·인증·오류 처리와 잠금 이후의 과정 상태를 준비한다.
    @BeforeEach
    void setUp() {
        var business = new Business("사업", 0, true);
        var organization = new OrgUnit("조직", 0, true, false);
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(organization, "id", 2L);
        course = new Course(business, organization, new CreateCourseRequest(
                "1", "DELETE-7", "2", "삭제 대상", LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 2, 1), null, List.of()));
        ReflectionTestUtils.setField(course, "id", 7L);
        when(courses.findLockedById(7L)).thenReturn(Optional.of(course));
        when(users.getReferenceById(1L)).thenReturn(new User("admin@example.com", "관리자", UserStatus.ACTIVE, null));
        when(session.currentUser(any())).thenReturn(current(UserRoleType.ADMIN, UserStatus.ACTIVE));
        var service = new CourseLifecycleService(courses, lifecycle, users, audits, mapper,
                Clock.fixed(now, ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new CourseLifecycleController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 종료일과 무관하게 이력이 있으면 보관하고 없으면 자식부터 제거하며 실제 처리를 감사한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletesOrArchivesAfterCheckingLockedHistory(boolean history) throws Exception {
        when(lifecycle.hasProcessingHistory(7L)).thenReturn(history);
        mvc.perform(delete("/api/admin/courses/7").param("version", "0")
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.courseId").value("7"))
                .andExpect(jsonPath("$.disposition").value(history ? "ARCHIVED" : "DELETED"));
        var order = inOrder(courses, lifecycle, audits);
        order.verify(courses).findLockedById(7L);
        order.verify(lifecycle).hasProcessingHistory(7L);
        if (history) {
            assertEquals(now, course.getDeletedAt());
            verify(courses, never()).delete(any(Course.class));
            verify(lifecycle, never()).deleteUnprocessedChildren(anyLong());
        } else {
            assertNull(course.getDeletedAt());
            order.verify(lifecycle).deleteUnprocessedChildren(7L);
            order.verify(courses).delete(course);
        }
        order.verify(courses).flush();
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        order.verify(audits).saveAndFlush(audit.capture());
        assertEquals(history ? "COURSE_ARCHIVE" : "COURSE_DELETE", audit.getValue().getAction());
        assertEquals("COURSE", audit.getValue().getTargetType());
        assertEquals(7L, audit.getValue().getTargetId());
        assertEquals(now, audit.getValue().getCreatedAt());
        assertEquals("DELETE-7", mapper.readTree(audit.getValue().getBeforeData()).get("externalKey").asString());
        assertEquals("ADMIN", mapper.readTree(audit.getValue().getAfterData()).get("actorRole").asString());
    }

    // 오래된 버전·이미 보관한 과정은 이력 조회나 데이터 변경 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"false,1", "true,0"})
    void rejectsStaleOrAlreadyArchivedCourse(boolean archived, long version) throws Exception {
        if (archived) course.archive(now);
        mvc.perform(delete("/api/admin/courses/7").param("version", String.valueOf(version))
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        verifyNoInteractions(lifecycle, audits);
        verify(courses, never()).delete(any(Course.class));
    }

    // ID·version 누락·형식·범위 오류는 저장소를 읽기 전에 400으로 반환한다.
    @ParameterizedTest
    @CsvSource({"0,0", "abc,0", "9223372036854775808,0", "7,-1", "7,abc", "7,"})
    void rejectsInvalidRequest(String id, String version) throws Exception {
        var request = delete("/api/admin/courses/" + id).header("Origin", "http://localhost:5173");
        if (version != null) request.param("version", version);
        mvc.perform(request).andExpect(status().isBadRequest());
        verifyNoInteractions(courses, lifecycle, audits);
    }

    // 없는 과정은 권한 확인 후 404이며 감사나 자식 삭제를 남기지 않는다.
    @Test
    void rejectsMissingCourse() throws Exception {
        when(courses.findLockedById(7L)).thenReturn(Optional.empty());
        mvc.perform(delete("/api/admin/courses/7").param("version", "0")
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(lifecycle, audits);
    }

    // 리더·담당자·열람 전용은 과정 삭제·보관 권한을 얻지 않는다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"LEADER", "ASSIGNEE", "VIEWER"})
    void rejectsNonAdministrator(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(current(role, UserStatus.ACTIVE));
        mvc.perform(delete("/api/admin/courses/7").param("version", "0")
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        verifyNoInteractions(courses, lifecycle, audits);
    }

    // 승인 대기·비활성 관리자는 삭제 전에 현재 계정 상태로 차단한다.
    @ParameterizedTest
    @CsvSource({"PENDING,APPROVAL_REQUIRED", "INACTIVE,ACCOUNT_INACTIVE"})
    void rejectsUnavailableAccount(UserStatus state, String code) throws Exception {
        when(session.currentUser(any())).thenReturn(current(UserRoleType.ADMIN, state));
        mvc.perform(delete("/api/admin/courses/7").param("version", "0")
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(code));
        verifyNoInteractions(courses, lifecycle, audits);
    }

    // 허용 Origin 없는 삭제와 미로그인 요청은 서비스에 진입하지 않는다.
    @Test
    void requiresSessionAndAllowedOrigin() throws Exception {
        mvc.perform(delete("/api/admin/courses/7").param("version", "0"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(delete("/api/admin/courses/7").param("version", "0")
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(courses, lifecycle, audits);
    }

    // 서비스가 직접 검사할 현재 계정 상태와 관리자 여부를 구성한다.
    private AuthResponse current(UserRoleType role, UserStatus state) {
        return new AuthResponse(new AuthResponse.UserInfo("1", "admin@example.com", "관리자", state,
                null, List.of(), List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null))));
    }
}

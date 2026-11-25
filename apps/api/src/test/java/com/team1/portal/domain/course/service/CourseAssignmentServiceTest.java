package com.team1.portal.domain.course.service;

import jakarta.persistence.EntityManager;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import tools.jackson.databind.json.JsonMapper;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CourseAssignmentServiceTest {
    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final CourseAssignmentPolicy policy = new CourseAssignmentPolicy(new TaskReadPolicy());
    private final CourseAssignmentService service = new CourseAssignmentService(courses, assignments, areas, policy,
            mock(UserRepository.class), mock(TaskRepository.class), mock(AuditLogRepository.class), JsonMapper.builder().build(),
            Clock.fixed(Instant.parse("2026-11-09T15:00:00Z"), ZoneOffset.UTC), mock(EntityManager.class));
    private final OrgUnit org = entity(new OrgUnit("조직", 0, true, false), 1L);
    private final Business business = entity(new Business("사업", 0, true), 1L);
    private final Area first = entity(new Area("area1", "영역 1", 0, true, false), 1L);
    private final Area second = entity(new Area("area2", "영역 2", 1, true, false), 2L);
    private final Course course = entity(new Course(business, org, new CreateCourseRequest("1", "C-1", "1", "과정",
            LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), null, List.of())), 21L);
    private final User active = entity(new User("a@example.com", "정상 담당자", UserStatus.ACTIVE, org), 3L);
    private final User inactive = entity(new User("b@example.com", "비활성 담당자", UserStatus.INACTIVE, org), 4L);

    // 실제 조회·처리 정책을 사용하고 현재 과정·전체 영역·배정 조회만 대체
    @BeforeEach
    void setUp() {
        when(courses.findById(21L)).thenReturn(Optional.of(course));
        when(areas.findAll()).thenReturn(List.of(first, second));
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(new CourseAssignee(course, first, inactive), new CourseAssignee(course, first, active)));
    }

    // 관리자는 비활성 담당자와 현재 이름·상태를 같은 사용자 ID 순으로 조회
    @Test
    void returnsSortedCurrentAssignmentsIncludingInactiveUsers() {
        ReflectionTestUtils.setField(course, "version", 5L);
        var result = service.context(user("1", role(UserRoleType.ADMIN, null, null, null)), "21");
        assertEquals(5, result.course().version());
        var group = result.course().assignees().getFirst();
        assertEquals(List.of("3", "4"), group.userIds());
        assertEquals(List.of("정상 담당자", "비활성 담당자"), group.users().stream().map(value -> value.name()).toList());
        assertEquals(UserStatus.INACTIVE, group.users().getLast().status());
        assertEquals(course.getOrgUnit().getName(), result.course().orgUnitName());
        assertEquals(first.getName(), group.areaName());
        assertEquals(inactive.getEmail(), group.users().getLast().email());
        assertTrue(result.permissions().canReplaceAssignments());
        verify(courses, never()).save(any());
        verify(assignments, never()).saveAll(any());
    }

    // 조직 리더는 지정 조직만 전체 조회·비활성 배정 처리 가능
    @Test
    void limitsOrganizationLeaderToItsAssignedOrganization() {
        assertTrue(service.context(user("1", role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1", null)), "21")
                .permissions().canReplaceAssignments());
        assertCode(ErrorCode.ACCESS_DENIED,
                () -> service.context(user("2", role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "2", null)), "21"));
    }

    // 자기 조직의 영역 리더는 전체를 읽어도 실제 비활성 배정 처리 범위는 지정 영역뿐
    @Test
    void separatesAreaLeaderFullReadFromProcessingScope() {
        var user = user("1", role(UserRoleType.LEADER, LeaderType.AREA, null, "1"));
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(new CourseAssignee(course, second, inactive)));
        var result = service.context(user, "21");
        assertEquals("2", result.course().assignees().getFirst().areaId());
        assertFalse(result.permissions().canReplaceAssignments());
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(new CourseAssignee(course, first, inactive)));
        assertTrue(service.context(user, "21").permissions().canReplaceAssignments());
    }

    // 다른 조직의 지정 영역만 읽을 수 있는 리더에게는 전체 배정을 공개하지 않음
    @Test
    void rejectsPartialAreaVisibilityButCombinesValidReadRoles() {
        var leader = role(UserRoleType.LEADER, LeaderType.AREA, null, "1");
        assertCode(ErrorCode.ACCESS_DENIED, () -> service.context(user("2", leader), "21"));
        var viewer = new AuthResponse.RoleInfo(UserRoleType.VIEWER, RoleScopeType.ALL, null,
                ViewerTargetRole.LEADER, null);
        assertTrue(service.context(user("2", leader, viewer), "21").permissions().canReplaceAssignments());
    }

    // 담당자나 열람 전용만으로는 전체 배정 변경용 조회 권한을 얻지 않음
    @Test
    void refusesAssigneeAndViewerWithoutActualLeaderRole() {
        assertCode(ErrorCode.ACCESS_DENIED,
                () -> service.context(user("1", role(UserRoleType.ASSIGNEE, null, "1", null)), "21"));
        var viewer = new AuthResponse.RoleInfo(UserRoleType.VIEWER, RoleScopeType.ALL, null,
                ViewerTargetRole.LEADER, null);
        assertCode(ErrorCode.ACCESS_DENIED, () -> service.context(user("1", viewer), "21"));
    }

    // 폐쇄 조직의 리더 범위는 기존 업무 정책을 그대로 사용
    @Test
    void reusesClosedOrganizationLeaderScope() {
        ReflectionTestUtils.setField(org, "closed", true);
        assertTrue(service.context(user("2", role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "2", null)), "21")
                .permissions().canReplaceAssignments());
    }

    // KST 종료일 경과는 일반 권한과 관리자 예외 범위를 구분하고 종료일 당일까지는 일반 허용
    @Test
    void separatesEndedAdminExceptionFromGeneralPermissions() {
        var admin = user("1", role(UserRoleType.ADMIN, null, null, null));
        var leader = user("1", role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1", null));
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2026, 11, 9));
        var result = service.context(admin, "21");
        assertTrue(result.course().isReadOnly());
        assertFalse(result.permissions().canReplaceAssignments());
        assertTrue(result.permissions().canReplaceEndedAssignments());
        assertFalse(service.context(leader, "21").permissions().canReplaceEndedAssignments());
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2026, 11, 10));
        assertTrue(service.context(leader, "21").permissions().canReplaceAssignments());
    }

    // 정상 배정만 있으면 리더의 변경 권한은 false이며 비활성 영역의 새 교체도 허용하지 않음
    @Test
    void requiresInactiveAssignmentInActiveProcessingArea() {
        var leader = user("1", role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1", null));
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(new CourseAssignee(course, first, active)));
        assertFalse(service.context(leader, "21").permissions().canReplaceAssignments());
        ReflectionTestUtils.setField(first, "active", false);
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(new CourseAssignee(course, first, inactive)));
        assertFalse(service.context(leader, "21").permissions().canReplaceAssignments());
    }

    // 영역이 전혀 없는 초기 설정은 자기 조직 리더만 빈 배정을 조회 가능
    @Test
    void handlesEmptyAreaConfigurationWithoutGrantingForeignScope() {
        when(areas.findAll()).thenReturn(List.of());
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L))).thenReturn(List.of());
        assertTrue(service.context(user("1", role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1", null)), "21")
                .course().assignees().isEmpty());
        assertCode(ErrorCode.ACCESS_DENIED,
                () -> service.context(user("2", role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "2", null)), "21"));
    }

    // 미로그인·비활성은 DB 조회 전 거부하며 보관·없는 대상·잘못된 ID는 각 공통 오류로 구분
    @Test
    void checksAccountAndLookupFailures() {
        assertCode(ErrorCode.UNAUTHENTICATED, () -> service.context(null, "21"));
        var admin = user("1", role(UserRoleType.ADMIN, null, null, null));
        for (var status : List.of(UserStatus.PENDING, UserStatus.INACTIVE)) {
            var denied = new AuthResponse.UserInfo("1", "a@example.com", "사용자", status, null, List.of(), admin.roles());
            assertThrows(BusinessException.class, () -> service.context(denied, "21"));
        }
        verifyNoInteractions(courses, assignments, areas);
        assertCode(ErrorCode.NOT_FOUND, () -> service.context(admin, "99"));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.context(admin, "0"));
    }

    // 보관 과정의 전체 배정은 관리자에게만 표시하고 교체 권한은 주지 않는다.
    @Test
    void allowsOnlyAdminToReadArchivedAssignments() {
        course.archive(Instant.parse("2026-11-09T15:00:00Z"));
        var admin = user("1", role(UserRoleType.ADMIN, null, null, null));
        var leader = user("1", role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1", null));

        var result = service.context(admin, "21");

        assertTrue(result.course().isReadOnly());
        assertEquals(List.of("3", "4"), result.course().assignees().getFirst().userIds());
        assertFalse(result.permissions().canReplaceAssignments());
        assertFalse(result.permissions().canReplaceEndedAssignments());
        assertCode(ErrorCode.CONFLICT, () -> service.context(leader, "21"));
    }

    // 현재 조직과 복수 역할을 가진 인증 응답 준비
    private AuthResponse.UserInfo user(String orgId, AuthResponse.RoleInfo... roles) {
        return new AuthResponse.UserInfo("1", "leader@example.com", "리더", UserStatus.ACTIVE,
                new AuthResponse.OrgUnitInfo(orgId, "조직"), List.of(), List.of(roles));
    }

    // 조직 리더와 영역 리더의 지정 범위를 서로 구분해 준비
    private AuthResponse.RoleInfo role(UserRoleType role, LeaderType type, String orgId, String areaId) {
        return new AuthResponse.RoleInfo(role, orgId == null ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                type, null, orgId == null ? null : new AuthResponse.OrgUnitInfo(orgId, "조직"),
                areaId == null ? null : new AuthResponse.AreaInfo(areaId, "영역"));
    }

    // 공통 오류 코드를 검증
    private void assertCode(ErrorCode code, Runnable action) {
        assertEquals(code, assertThrows(BusinessException.class, action::run).getErrorCode());
    }

    // DB 없이 시험 대상 ID를 부여
    private static <T> T entity(T value, long id) {
        ReflectionTestUtils.setField(value, "id", id);
        return value;
    }
}

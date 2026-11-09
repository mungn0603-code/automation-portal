package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskReadPolicyTest {
    private final TaskReadPolicy policy = new TaskReadPolicy();

    // N 담당자는 대상이 Y여도 자기 배정만 조회하고 Y 담당자는 같은 담당 과정의 N 영역도 조회
    @Test
    void assigneeUsesOwnAreaSettingInsteadOfTargetAreaSetting() {
        var role = role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, "1");
        var denied = user(role);
        var allowed = new AuthResponse.UserInfo(denied.id(), denied.email(), denied.name(), denied.status(),
                denied.orgUnit(), List.of(new AuthResponse.AreaInfo("2", "담당 영역", true)), denied.roles());
        assertTrue(policy.canRead(denied, course("1", false), area("2", false), true, true));
        assertFalse(policy.canRead(denied, course("1", false), area("9", true), true, false));
        assertTrue(policy.canRead(allowed, course("1", false), area("9", false), true, false));
        assertFalse(policy.canRead(allowed, course("1", false), area("9", true), false, false));
        assertFalse(policy.canRead(allowed, course("3", false), area("9", true), true, true));
        assertFalse(policy.canRead(allowed, course("1", true), area("9", false), true, false));
    }

    // 소속 영역이 없거나 복수이면 추가 열람만 차단하고 현재 배정·별도 역할 권한은 유지
    @Test
    void invalidAreaCountDoesNotGrantCrossAreaAccess() {
        var assignee = user(role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, "1"));
        for (List<AuthResponse.AreaInfo> areas : List.of(
                List.<AuthResponse.AreaInfo>of(),
                List.of(new AuthResponse.AreaInfo("2", "허용 영역", true),
                        new AuthResponse.AreaInfo("3", "불허 영역", false)),
                List.of(new AuthResponse.AreaInfo("2", "허용 영역", true),
                        new AuthResponse.AreaInfo("3", "허용 영역", true)))) {
            var current = new AuthResponse.UserInfo(assignee.id(), assignee.email(), assignee.name(),
                    assignee.status(), assignee.orgUnit(), areas, assignee.roles());
            assertFalse(policy.canRead(current, course("1", false), area("9", true), true, false));
            assertTrue(policy.canRead(current, course("1", false), area("2", false), true, true));
            for (var extra : List.of(
                    role(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null),
                    role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.ORG_UNIT, null, "1"))) {
                var combined = new AuthResponse.UserInfo(current.id(), current.email(), current.name(),
                        current.status(), current.orgUnit(), areas, List.of(assignee.roles().getFirst(), extra));
                assertTrue(policy.canRead(combined, course("1", false), area("9", false), true, false));
            }
        }
    }

    // 영역 리더의 같은 조직 열람 권한은 처리 권한과 구분하고 폐쇄 조직 예외는 유지
    @Test
    void leaderProcessingUsesDesignatedScopeAndClosedOrganizationException() {
        var task = mock(Task.class);
        when(task.getCourse()).thenReturn(course("1", false));
        when(task.getArea()).thenReturn(area("9", false));
        var orgLeader = user(role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                LeaderType.ORG_UNIT, null, "1"));
        var areaLeader = user(role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                LeaderType.AREA, null, "1"));
        assertTrue(policy.canProcessAsLeader(orgLeader, task));
        assertTrue(policy.canRead(areaLeader, task.getCourse(), task.getArea(), false, false));
        assertFalse(policy.canProcessAsLeader(areaLeader, task));
        when(task.getCourse()).thenReturn(course("3", false));
        assertFalse(policy.canProcessAsLeader(orgLeader, task));
        when(task.getArea()).thenReturn(area("2", false));
        assertTrue(policy.canProcessAsLeader(areaLeader, task));
        when(task.getCourse()).thenReturn(course("3", true));
        assertTrue(policy.canProcessAsLeader(orgLeader, task));
        assertTrue(policy.canProcessAsLeader(areaLeader, task));
        assertFalse(policy.canProcessAsLeader(user(role(UserRoleType.VIEWER, RoleScopeType.ALL,
                null, ViewerTargetRole.ADMIN, null)), task));
    }

    // P01(조회 부분): 조직 단위 리더는 지정 조직 전체를 보고 다른 조직은 별도 역할이 있어야 조회
    // 조직 단위 1 리더가 조직 단위 2 과정의 요약, 할 일, 확인 API 호출 - 거부 (전체 공개 조직 단위가 아니면)
    @Test
    void P01_organizationLeaderReadsOwnRoleScope() {
        var leader = user(role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.ORG_UNIT, null, "1"));
        assertTrue(policy.canRead(leader, course("1", false), area("9", false), false, false));
        assertFalse(policy.canRead(leader, course("3", false), area("2", false), false, false));
    }

    // T056(조회 부분): 영역 리더는 자기 조직의 다른 영역과 타 조직의 지정 영역을 조회
    // 영역 2 리더(조직 단위 리더 아님)가 자기 조직의 영역 1 할 일 조회 - 성공 (보기만, 확인 버튼 없음)
    @Test
    void T056_areaLeaderReadsOwnOrganizationAndDesignatedArea() {
        var leader = user(role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.AREA, null, "1"));
        assertTrue(policy.canRead(leader, course("1", false), area("9", false), false, false));
        assertTrue(policy.canRead(leader, course("3", false), area("2", false), false, false));
        assertFalse(policy.canRead(leader, course("3", false), area("9", true), false, false));
    }

    // 여러 역할의 조회 범위는 합산하고 all로 전환해도 배정 필터만 해제
    @Test
    void combinesRolesAndIntersectsMineScope() {
        var combined = user(
                role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.ORG_UNIT, null, "3"),
                role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, "1")
        );
        assertTrue(policy.canRead(combined, course("3", false), area("9", false), false, false));
        assertTrue(policy.canRead(combined, course("1", false), area("2", false), true, true));
        assertFalse(policy.matchesScope("mine", false));
        assertTrue(policy.matchesScope("mine", true));
        assertTrue(policy.matchesScope("all", false));
        assertFalse(policy.canRead(combined, course("4", false), area("9", false), false, false));
    }

    // T037: 담당자의 폐쇄 조직 조회 거부를 권한 판정에서 검증
    // 담당자가 폐쇄 조직 과정 조회 - 보이지 않음
    @Test
    void T037_closedOrganizationRequiresActualLeaderOrAdmin() {
        var closed = course("3", true);
        assertTrue(policy.canRead(user(role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                LeaderType.ORG_UNIT, null, "1")), closed, area("9", false), false, false));
        assertFalse(policy.canRead(user(role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT,
                null, null, "3")), closed, area("2", true), true, true));
        assertFalse(policy.canRead(user(role(UserRoleType.VIEWER, RoleScopeType.ALL,
                null, ViewerTargetRole.ADMIN, null)), closed, area("2", false), false, false));
    }

    // T051: 조직1 리더+영역2 리더라도 조직2의 영역1 조회는 거부
    // 같은 사람이 조직 2의 영역 1 할 일 조회 - 거부
    @Test
    void T051_combinedLeaderCannotReadUnassignedAreaInOtherOrganization() {
        var combined = user(
                role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.ORG_UNIT, null, "1"),
                role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.AREA, null, "1")
        );
        assertFalse(policy.canRead(combined, course("2", false), area("1", false), false, false));
        assertTrue(policy.canRead(combined, course("2", false), area("2", false), false, false));
    }

    // 보관 과정은 관리자만 열람하며 종료일이 지난 일반 과정은 기존 조회 범위 유지
    @Test
    void archivedCoursesRequireAdminButEndedCoursesRemainReadable() {
        var course = course("1", false);
        var assignee = user(role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, "1"));
        assertTrue(policy.canRead(assignee, course, area("2", false), true, true));
        ReflectionTestUtils.setField(course, "deletedAt", Instant.parse("2027-04-01T00:00:00Z"));
        assertFalse(policy.canRead(assignee, course, area("2", false), true, true));
        assertTrue(policy.canRead(user(role(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)),
                course, area("2", false), false, false));
    }

    // 열람 전용은 지정 조직·영역 범위만 조회하며 화면 종류가 범위를 확대하지 않음
    @Test
    void viewerUsesDeclaredScopeAndAssigneeAreas() {
        var viewer = user(role(UserRoleType.VIEWER, RoleScopeType.ORG_UNIT, null, ViewerTargetRole.ASSIGNEE, "1"));
        assertTrue(policy.canRead(viewer, course("1", false), area("2", false), false, false));
        assertFalse(policy.canRead(viewer, course("1", false), area("9", true), false, false));
        assertFalse(policy.canRead(viewer, course("3", false), area("2", false), false, false));
    }

    // 담당 영역을 추가해도 다른 조직에 대한 영역 리더 권한은 확대되지 않음
    @Test
    void assigneeAreasDoNotExpandLeaderScope() {
        var leader = new AuthResponse.UserInfo("1", "a@example.com", "복합 역할", UserStatus.ACTIVE,
                new AuthResponse.OrgUnitInfo("1", "자기 조직"),
                List.of(new AuthResponse.AreaInfo("1", "담당 영역"), new AuthResponse.AreaInfo("2", "영역2")),
                List.of(role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, "1"),
                        role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.AREA, null, "1")));
        assertFalse(policy.canRead(leader, course("3", false), area("1", false), false, false));
        assertTrue(policy.canRead(leader, course("3", false), area("2", false), false, false));
        assertTrue(policy.canRead(leader, course("1", false), area("1", false), false, false));
        var missingScope = user(new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                LeaderType.AREA, null, new AuthResponse.OrgUnitInfo("1", "조직")));
        assertFalse(policy.canRead(missingScope, course("3", false), area("2", false), false, false));
    }

    // T023(승인 상태 검사 부분): 비로그인·승인 대기·비활성 사용자에게 공통 인증 오류 반환
    // 승인 대기 계정이 업무 API 호출 - 거부 (업무 화면 접근 불가)
    @Test
    void T023_rejectsUnavailableAccounts() {
        assertCode(ErrorCode.UNAUTHENTICATED, null);
        for (var status : List.of(UserStatus.PENDING, UserStatus.INACTIVE)) {
            var user = new AuthResponse.UserInfo("1", "a@example.com", "사용자", status, null, List.of(), List.of());
            assertCode(status == UserStatus.PENDING ? ErrorCode.APPROVAL_REQUIRED : ErrorCode.ACCOUNT_INACTIVE, user);
        }
    }

    // 공통 인증 오류 코드 검증
    private void assertCode(ErrorCode code, AuthResponse.UserInfo user) {
        var error = assertThrows(BusinessException.class, () ->
                policy.canRead(user, course("1", false), area("2", false), false, false));
        assertEquals(code, error.getErrorCode());
    }

    // 사용자 소속 조직1·지정 영역2와 역할들을 세션 응답으로 구성
    private static AuthResponse.UserInfo user(AuthResponse.RoleInfo... roles) {
        return new AuthResponse.UserInfo("1", "a@example.com", "사용자", UserStatus.ACTIVE,
                new AuthResponse.OrgUnitInfo("1", "조직1"),
                List.of(new AuthResponse.AreaInfo("2", "영역2")), List.of(roles));
    }

    // 역할별 조회 범위 시험값 생성
    private static AuthResponse.RoleInfo role(
            UserRoleType role, // 실제 역할
            RoleScopeType scope, // 조직 범위
            LeaderType leaderType, // 리더 유형
            ViewerTargetRole viewerTarget, // 열람할 화면 종류
            String orgId // 역할 적용 조직, ALL이면 null
    ) {
        return new AuthResponse.RoleInfo(role, scope, leaderType, viewerTarget,
                orgId == null ? null : new AuthResponse.OrgUnitInfo(orgId, "조직"),
                leaderType == LeaderType.AREA ? new AuthResponse.AreaInfo("2", "리더 지정 영역") : null);
    }

    // 종료일이 지난 과정도 조회 권한과 별개임을 확인할 과정 생성
    private static Course course(String orgId, boolean closed) {
        var org = new OrgUnit("조직", 0, true, closed);
        ReflectionTestUtils.setField(org, "id", Long.valueOf(orgId));
        return new Course(new Business("사업", 0, true), org,
                new CreateCourseRequest("1", "C1", orgId, "과정",
                        LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 31), null, List.of()));
    }

    // 다른 영역 열람 허용 설정을 가진 영역 생성
    private static Area area(String id, boolean crossArea) {
        var area = new Area("A" + id, "영역" + id, 0, true, crossArea);
        ReflectionTestUtils.setField(area, "id", Long.valueOf(id));
        return area;
    }
}

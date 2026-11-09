package com.team1.portal.domain.user.entity;

import com.team1.portal.domain.organization.entity.OrgUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UserRoleTest {
    private final User user = new User("test@example.com", "테스트", UserStatus.ACTIVE, null);
    private final OrgUnit org = new OrgUnit("조직", 1, true, false);

    // 리더 유형별 조직 범위를 유지하고 영역 리더만 별도 영역 지정
    @Test
    void bothLeaderTypesKeepTheSameOrganizationScope() {
        for (LeaderType type : LeaderType.values()) {
            UserRole role = new UserRole(user, UserRoleType.LEADER,
                    RoleScopeType.ORG_UNIT, org, type, null,
                    type == LeaderType.AREA ? new com.team1.portal.domain.organization.entity.Area(
                            "A2", "영역2", 0, true, false) : null);
            assertEquals(type, role.getLeaderType());
            assertEquals(RoleScopeType.ORG_UNIT, role.getScopeType());
            assertSame(org, role.getOrgUnit());
        }
    }

    // 영역 리더의 누락된 영역과 다른 역할의 불필요한 영역은 거부
    @Test
    void requiresAreaOnlyForAreaLeader() {
        assertThrows(IllegalArgumentException.class, () -> new UserRole(user,
                UserRoleType.LEADER, RoleScopeType.ORG_UNIT, org, LeaderType.AREA, null));
        var area = new com.team1.portal.domain.organization.entity.Area("A2", "영역2", 0, true, false);
        assertThrows(IllegalArgumentException.class, () -> new UserRole(user,
                UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, org, null, null, area));
    }

    // 열람 전용 화면 종류가 실제 역할을 바꾸지 않음
    @Test
    void allViewerScreensRemainViewerRoles() {
        for (ViewerTargetRole target : ViewerTargetRole.values()) {
            UserRole role = new UserRole(user, UserRoleType.VIEWER,
                    RoleScopeType.ALL, null, null, target);
            assertEquals(UserRoleType.VIEWER, role.getRole());
            assertEquals(target, role.getViewerTargetRole());
        }
    }

    @Test
    void missingOrUnrelatedMetadataIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new UserRole(user,
                UserRoleType.LEADER, RoleScopeType.ORG_UNIT, org, null, null));
        assertThrows(IllegalArgumentException.class, () -> new UserRole(user,
                UserRoleType.VIEWER, RoleScopeType.ALL, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new UserRole(user,
                UserRoleType.ADMIN, RoleScopeType.ALL, null, LeaderType.AREA, null));
        assertThrows(IllegalArgumentException.class, () -> new UserRole(user,
                UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, org, null, ViewerTargetRole.ADMIN));
    }

    @Test
    void metadataDoesNotBypassScopeValidation() {
        assertThrows(IllegalArgumentException.class, () -> new UserRole(user,
                UserRoleType.LEADER, RoleScopeType.ALL, null, LeaderType.AREA, null));
        assertThrows(IllegalArgumentException.class, () -> new UserRole(user,
                UserRoleType.VIEWER, RoleScopeType.ORG_UNIT, null, null, ViewerTargetRole.LEADER));
    }
}

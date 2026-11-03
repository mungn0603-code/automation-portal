package com.team1.portal.domain.user.entity;

import com.team1.portal.domain.organization.entity.OrgUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UserRoleTest {
    private final User user = new User("test@example.com", "테스트", UserStatus.ACTIVE, null);
    private final OrgUnit org = new OrgUnit("조직", 1, true, false);

    @Test
    void bothLeaderTypesKeepTheSameOrganizationScope() {
        for (LeaderType type : LeaderType.values()) {
            UserRole role = new UserRole(user, UserRoleType.LEADER,
                    RoleScopeType.ORG_UNIT, org, type, null);
            assertEquals(type, role.getLeaderType());
            assertEquals(RoleScopeType.ORG_UNIT, role.getScopeType());
            assertSame(org, role.getOrgUnit());
        }
    }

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

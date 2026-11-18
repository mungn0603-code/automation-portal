package com.team1.portal.domain.user;

import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.dto.*;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRoleRepository;
import com.team1.portal.domain.user.service.UserManagementService;
import com.team1.portal.domain.user.service.UserRoleGrantService;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class UserAccessPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private UserManagementService management;

    @Autowired
    private UserRoleGrantService grants;

    @Autowired
    private AuthUserService auth;

    @Autowired
    private UserRoleRepository roles;

    // 관리자 전체·리더 실제 조직 조회와 역할만의 버전 증가·기존 역할 ID 보존을 함께 검증한다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"ADMIN", "LEADER"})
    void scopesUsersAndAppendsRolesWithoutReplacingSettings(UserRoleType actorRole) {
        String key = "access-" + UUID.randomUUID();
        var own = new OrgUnit(key, 0, true, false);
        var other = new OrgUnit(key + "other", 1, true, false);
        var closed = new OrgUnit(key + "closed", 2, true, true);
        var leaderArea = new Area(key + "1", key + "1", 0, true, true);
        var targetArea = new Area(key + "2", key + "2", 1, true, true);
        for (var entity : List.of(own, other, closed, leaderArea, targetArea)) {
            em.persist(entity);
        }
        var actor = user(key + "actor", UserStatus.ACTIVE, own);
        em.persist(new UserRole(actor, actorRole,
                actorRole == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                actorRole == UserRoleType.ADMIN ? null : own,
                actorRole == UserRoleType.LEADER ? LeaderType.ORG_UNIT : null, null, null));
        em.persist(new UserRole(actor, UserRoleType.LEADER, RoleScopeType.ORG_UNIT, own,
                LeaderType.AREA, null, leaderArea));
        var target = user(key + "target", UserStatus.ACTIVE, own);
        em.persist(new UserArea(target, targetArea));
        em.persist(new UserRole(target, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, own, null, null));
        em.persist(new UserRole(target, UserRoleType.VIEWER, RoleScopeType.ALL, null, null, ViewerTargetRole.LEADER));
        user(key + "pending", UserStatus.PENDING, own);
        var unassigned = user(key + "unassigned", UserStatus.PENDING, null);
        var otherPending = user(key + "otherPending", UserStatus.PENDING, other);
        var outsider = user(key + "other", UserStatus.ACTIVE, other);
        user(key + "closed", UserStatus.ACTIVE, closed);
        em.flush();
        em.clear();
        var current = auth.currentUser(actor.getId()).user();
        var query = new UserManagementQuery(null, null, null, key, 0, 20);
        var page = management.managedList(current, query);
        assertEquals(actorRole == UserRoleType.ADMIN ? 7 : 3, page.totalElements());
        var pending = management.managedList(current,
                new UserManagementQuery(UserStatus.PENDING, null, null, key, 0, 20));
        assertEquals(3, pending.totalElements());
        assertTrue(pending.items().stream().anyMatch(item -> item.id().equals(unassigned.getId().toString())));
        assertTrue(pending.items().stream().anyMatch(item -> item.id().equals(otherPending.getId().toString())));
        assertEquals(unassigned.getId().toString(), management.managedDetail(current,
                unassigned.getId().toString()).user().id());
        assertEquals(otherPending.getId().toString(), management.managedDetail(current,
                otherPending.getId().toString()).user().id());
        var pendingPage = management.managedList(current,
                new UserManagementQuery(UserStatus.PENDING, null, null, key, 1, 1));
        assertEquals(3, pendingPage.totalElements());
        assertEquals(3, pendingPage.totalPages());
        assertEquals(1, pendingPage.items().size());
        var searched = management.managedList(current, new UserManagementQuery(
                UserStatus.PENDING, null, null, key + "unassigned", 0, 20));
        assertEquals(1, searched.totalElements());
        assertEquals(unassigned.getId().toString(), searched.items().getFirst().id());
        assertEquals(0, management.managedList(current, new UserManagementQuery(
                UserStatus.PENDING, null, UserRoleType.ASSIGNEE, key, 0, 20)).totalElements());
        assertEquals(1, management.managedList(current, new UserManagementQuery(
                UserStatus.PENDING, own.getId().toString(), null, key, 0, 20)).totalElements());
        var originalIds = roles.findAllByUser_Id(target.getId()).stream().map(UserRole::getId).collect(Collectors.toSet());
        var additional = List.of(new ApproveUserRequest.Role(
                UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                actorRole == UserRoleType.ADMIN ? LeaderType.AREA : LeaderType.ORG_UNIT,
                null, actorRole == UserRoleType.ADMIN ? targetArea.getId().toString() : null
        ));
        var result = grants.grant(current, target.getId().toString(), new GrantUserRolesRequest(0L, additional));
        assertEquals(1, result.user().version());
        assertEquals(3, result.user().roles().size());
        assertEquals(List.of(targetArea.getId().toString()), result.user().areas().stream()
                .map(area -> area.id()).toList());
        var same = grants.grant(current, target.getId().toString(), new GrantUserRolesRequest(1L, additional));
        assertEquals(1, same.user().version());
        var followupActor = current;
        if (actorRole == UserRoleType.LEADER) {
            var admin = user(key + "admin", UserStatus.ACTIVE, own);
            em.persist(new UserRole(admin, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
            em.flush();
            followupActor = auth.currentUser(admin.getId()).user();
        }
        var nextRole = List.of(new ApproveUserRequest.Role(
                UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                actorRole == UserRoleType.ADMIN ? LeaderType.ORG_UNIT : LeaderType.AREA,
                null, actorRole == UserRoleType.ADMIN ? null : targetArea.getId().toString()
        ));
        var next = grants.grant(followupActor, target.getId().toString(), new GrantUserRolesRequest(1L, nextRole));
        assertEquals(2, next.user().version());
        assertEquals(4, next.user().roles().size());
        assertEquals(2, grants.grant(followupActor, target.getId().toString(),
                new GrantUserRolesRequest(2L, nextRole)).user().version());
        em.flush();
        em.clear();
        var savedIds = roles.findAllByUser_Id(target.getId()).stream().map(UserRole::getId).collect(Collectors.toSet());
        assertTrue(savedIds.containsAll(originalIds));
        assertEquals(4, auth.currentUser(target.getId()).user().roles().size());
        assertEquals(2L, em.createQuery("""
                select count(a) from AuditLog a where a.targetType = 'USER' and a.targetId = :id
                  and a.action = 'USER_ROLES_GRANT'
                """, Long.class).setParameter("id", target.getId()).getSingleResult());
        if (actorRole == UserRoleType.LEADER) {
            var error = assertThrows(BusinessException.class,
                    () -> management.managedDetail(current, outsider.getId().toString()));
            assertEquals(ErrorCode.ACCESS_DENIED, error.getErrorCode());
            assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(BusinessException.class,
                    () -> grants.grant(current, outsider.getId().toString(),
                            new GrantUserRolesRequest(0L, additional))).getErrorCode());
        } else {
            assertEquals(outsider.getId().toString(), management.managedDetail(current,
                    outsider.getId().toString()).user().id());
        }
    }

    // 검색 결과를 다른 데이터와 구분할 수 있도록 고유한 이름으로 사용자를 저장한다.
    private User user(String key, UserStatus status, OrgUnit org) {
        var user = new User(key + "@example.com", key, status, org);
        em.persist(user);
        return user;
    }
}

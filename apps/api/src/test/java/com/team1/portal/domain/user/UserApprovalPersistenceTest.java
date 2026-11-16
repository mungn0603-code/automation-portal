package com.team1.portal.domain.user;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.dto.ApproveUserRequest;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.service.UserApprovalService;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class UserApprovalPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private UserApprovalService service;

    @Autowired
    private AuthUserService auth;

    @Autowired
    private ObjectMapper mapper;

    // 승인·버전 증가·기존 영역 보존·역할 교체·감사·현재 세션 반영·중복 거부를 실제 DB에서 검증한다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"ADMIN", "LEADER"})
    void persistsApprovalAndCurrentSessionRoles(UserRoleType approverRole) {
        String key = "approval-" + UUID.randomUUID();
        var org = new OrgUnit(key, 0, true, false);
        var area = new Area(key, key, 0, true, true);
        em.persist(org);
        em.persist(area);
        var actor = new User(key + "actor@example.com", "승인자", UserStatus.ACTIVE, org);
        var target = new User(key + "target@example.com", "가입자", UserStatus.PENDING, null);
        em.persist(actor);
        em.persist(target);
        em.persist(new UserRole(actor, approverRole,
                approverRole == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                approverRole == UserRoleType.ADMIN ? null : org,
                approverRole == UserRoleType.LEADER ? LeaderType.AREA : null, null,
                approverRole == UserRoleType.LEADER ? area : null));
        em.persist(new UserArea(target, area));
        em.persist(new UserRole(target, UserRoleType.VIEWER, RoleScopeType.ALL,
                null, null, ViewerTargetRole.ADMIN));
        em.flush();
        em.clear();
        var current = auth.currentUser(actor.getId()).user();
        var pending = auth.currentUser(target.getId()).user();
        assertEquals(UserStatus.PENDING, pending.status());
        assertTrue(pending.roles().isEmpty());
        var context = service.context(current, target.getId().toString(), org.getId().toString());
        var request = new ApproveUserRequest(context.version(), org.getId().toString(),
                List.of(area.getId().toString()), List.of(
                        new ApproveUserRequest.Role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, null),
                        new ApproveUserRequest.Role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                                approverRole == UserRoleType.ADMIN ? LeaderType.AREA : LeaderType.ORG_UNIT,
                                null, approverRole == UserRoleType.ADMIN ? area.getId().toString() : null)
                ));
        var response = service.approve(current, target.getId().toString(), request);
        assertEquals(context.version() + 1, response.user().version());
        em.flush();
        em.clear();
        var refreshed = auth.currentUser(target.getId()).user();
        assertEquals(UserStatus.ACTIVE, refreshed.status());
        assertEquals(org.getId().toString(), refreshed.orgUnit().id());
        assertEquals(1, refreshed.areas().size());
        assertEquals(2, refreshed.roles().size());
        assertTrue(refreshed.roles().stream().noneMatch(role -> role.role() == UserRoleType.VIEWER));
        var logs = em.createQuery("""
                select a from AuditLog a where a.targetType = 'USER'
                  and a.targetId = :id and a.action = 'USER_APPROVE'
                """, AuditLog.class).setParameter("id", target.getId()).getResultList();
        assertEquals(1, logs.size());
        assertEquals(actor.getId(), logs.getFirst().getActor().getId());
        var after = mapper.readTree(logs.getFirst().getAfterData());
        assertEquals("ACTIVE", after.get("user").get("status").asString());
        assertEquals(1, after.get("user").get("version").asLong());
        assertEquals(approverRole.name(), after.get("actorRole").asString());
        var error = assertThrows(BusinessException.class,
                () -> service.approve(current, target.getId().toString(), request));
        assertEquals(ErrorCode.CONFLICT, error.getErrorCode());
        assertEquals(1L, em.createQuery("""
                select count(a) from AuditLog a where a.targetType = 'USER'
                  and a.targetId = :id and a.action = 'USER_APPROVE'
                """, Long.class).setParameter("id", target.getId()).getSingleResult());
    }
}

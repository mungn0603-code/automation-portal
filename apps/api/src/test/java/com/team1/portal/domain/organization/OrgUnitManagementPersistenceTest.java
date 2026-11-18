package com.team1.portal.domain.organization;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.dto.CreateOrgUnitRequest;
import com.team1.portal.domain.organization.dto.UpdateOrgUnitRequest;
import com.team1.portal.domain.organization.dto.OptionQuery;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.service.OptionService;
import com.team1.portal.domain.organization.service.OrgUnitManagementService;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class OrgUnitManagementPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private OrgUnitManagementService service;

    @Autowired
    private OptionService options;

    // 조직 표시 변경은 소속·역할·보관 과정·폐쇄 상태를 유지하고 무변경의 버전·감사는 늘리지 않는다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preservesReferencesAndClosedPolicyWhileHidingAndShowing(boolean closed) {
        String key = "org-" + UUID.randomUUID();
        var actor = new User(key + "@example.com", "목록 관리자", UserStatus.ACTIVE, null);
        var business = new Business(key, 0, true);
        em.persist(actor);
        em.persist(business);
        em.flush();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        OrgUnit org;
        if (closed) {
            org = new OrgUnit(key, 10, true, true);
            em.persist(org);
            em.flush();
        } else {
            var created = service.create(admin, new CreateOrgUnitRequest(key, 10, true)).orgUnit();
            assertFalse(created.isClosed());
            assertEquals(0L, created.version());
            org = em.find(OrgUnit.class, Long.valueOf(created.id()));
        }
        long id = org.getId();
        String orgId = Long.toString(id);
        var member = new User(key + "-member@example.com", "기존 사용자", UserStatus.INACTIVE, org);
        em.persist(member);
        var role = new UserRole(member, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, org, null, null);
        em.persist(role);
        var course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), key, orgId,
                "기존 과정", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31), null, List.of()));
        ReflectionTestUtils.setField(course, "deletedAt", Instant.parse("2026-11-18T00:00:00Z"));
        em.persist(course);
        em.flush();
        var query = new OptionQuery(business.getId().toString(), "registration", null);
        assertEquals(!closed, options.orgUnits(admin, query).items().stream().anyMatch(item -> item.id().equals(orgId)));
        var hidden = service.update(admin, orgId, new UpdateOrgUnitRequest(0L, key + " 수정", 2, false)).orgUnit();
        assertEquals(1L, hidden.version());
        assertEquals(closed, hidden.isClosed());
        assertEquals(1L, hidden.courseCount());
        assertEquals(1L, hidden.userCount());
        assertTrue(hidden.isInUse());
        em.clear();
        assertEquals(id, em.find(User.class, member.getId()).getOrgUnit().getId());
        assertEquals(id, em.find(UserRole.class, role.getId()).getOrgUnit().getId());
        assertEquals(id, em.find(Course.class, course.getId()).getOrgUnit().getId());
        assertFalse(options.orgUnits(admin, query).items().stream().anyMatch(item -> item.id().equals(orgId)));
        var listed = service.list(admin, "inactive").items().stream()
                .filter(item -> item.id().equals(orgId)).findFirst().orElseThrow();
        assertEquals(closed, listed.isClosed());
        assertEquals(1L, listed.userCount());
        var shown = service.update(admin, orgId, new UpdateOrgUnitRequest(1L, key + " 수정", 2, true)).orgUnit();
        assertEquals(2L, shown.version());
        assertEquals(closed, shown.isClosed());
        assertEquals(2L, service.update(admin, orgId, new UpdateOrgUnitRequest(2L, key + " 수정", 2, true)).orgUnit().version());
        em.clear();
        assertEquals(!closed, options.orgUnits(admin, query).items().stream().anyMatch(item -> item.id().equals(orgId)));
        assertEquals(closed ? 2L : 3L, em.createQuery(
                "select count(a) from AuditLog a where a.targetType = 'ORG_UNIT' and a.targetId = :id", Long.class)
                .setParameter("id", id).getSingleResult());
        var roleOnly = new OrgUnit(key + " 역할 참조", 30, false, false);
        em.persist(roleOnly);
        em.persist(new UserRole(em.find(User.class, actor.getId()), UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                roleOnly, LeaderType.ORG_UNIT, null));
        em.flush();
        var roleUsage = service.list(admin, "inactive").items().stream()
                .filter(item -> item.id().equals(roleOnly.getId().toString())).findFirst().orElseThrow();
        assertEquals(0L, roleUsage.userCount());
        assertEquals(0L, roleUsage.courseCount());
        assertTrue(roleUsage.isInUse());
    }

    // 비활성 사용자·보관 과정·역할만 남은 경우 각각 조직 삭제를 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"USER", "COURSE", "ROLE"})
    void rejectsEachReferenceWithoutRemovingInactiveOrHistoricalRows(String kind) {
        String key = "org-usage-" + UUID.randomUUID();
        var org = new OrgUnit(key, 0, false, true);
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        em.persist(org);
        em.persist(actor);
        em.flush();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        switch (kind) {
            case "USER" -> em.persist(new User(key + "-member@example.com", "비활성 사용자", UserStatus.INACTIVE, org));
            case "COURSE" -> {
                var business = new Business(key, 0, false);
                em.persist(business);
                var course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), key,
                        org.getId().toString(), key, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31), null, List.of()));
                ReflectionTestUtils.setField(course, "deletedAt", Instant.parse("2026-11-18T00:00:00Z"));
                em.persist(course);
            }
            case "ROLE" -> em.persist(new UserRole(actor, UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                    org, LeaderType.ORG_UNIT, null));
            default -> throw new IllegalArgumentException("알 수 없는 조직 참조 종류");
        }
        em.flush();
        var listed = service.list(admin, "inactive").items().stream()
                .filter(item -> item.id().equals(org.getId().toString())).findFirst().orElseThrow();
        assertEquals(kind.equals("USER") ? 1L : 0L, listed.userCount());
        assertEquals(kind.equals("COURSE") ? 1L : 0L, listed.courseCount());
        assertTrue(listed.isInUse());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.delete(admin, org.getId().toString(), 0L)).getErrorCode());
        assertNotNull(em.find(OrgUnit.class, org.getId()));
        assertEquals(0L, em.createQuery(
                "select count(a) from AuditLog a where a.targetType = 'ORG_UNIT' and a.targetId = :id", Long.class)
                .setParameter("id", org.getId()).getSingleResult());
    }

    // 참조 없는 폐쇄 조직도 삭제할 수 있으며 감사는 보존하고 같은 이름으로 새 조직을 만들 수 있다.
    @Test
    void deletesUnusedOrganizationAndAllowsNameReuseWithoutLosingAudit() {
        String key = "org-delete-" + UUID.randomUUID();
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        em.persist(actor);
        var org = new OrgUnit(key, 0, false, true);
        em.persist(org);
        em.flush();
        long id = org.getId();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var result = service.delete(admin, Long.toString(id), 0L);
        em.clear();
        assertEquals(Long.toString(id), result.orgUnitId());
        assertNull(em.find(OrgUnit.class, id));
        var audit = em.createQuery(
                "select a from AuditLog a where a.targetType = 'ORG_UNIT' and a.targetId = :id",
                com.team1.portal.domain.audit.entity.AuditLog.class).setParameter("id", id).getSingleResult();
        assertEquals("ORG_UNIT_DELETE", audit.getAction());
        assertTrue(audit.getBeforeData().contains(key));
        assertTrue(audit.getAfterData().contains("ADMIN"));
        var created = service.create(admin, new CreateOrgUnitRequest(key, 0, true)).orgUnit();
        assertNotEquals(result.orgUnitId(), created.id());
        assertFalse(created.isClosed());
    }
}

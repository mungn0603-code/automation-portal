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
}

package com.team1.portal.domain.business;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.dto.CreateBusinessRequest;
import com.team1.portal.domain.business.dto.UpdateBusinessRequest;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.service.BusinessManagementService;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.service.OptionService;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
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
class BusinessManagementPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private BusinessManagementService service;

    @Autowired
    private OptionService options;

    // 이름·순서·숨김을 저장해도 과정 ID·소속을 유지하고 활성 선택 목록과 버전·감사를 함께 반영한다.
    @Test
    void preservesCourseReferencesAndTracksSettingsWithoutNoOpWrites() {
        String key = "business-" + UUID.randomUUID();
        var actor = new User(key + "@example.com", "목록 관리자", UserStatus.ACTIVE, null);
        var org = new OrgUnit(key, 0, true, false);
        em.persist(actor);
        em.persist(org);
        em.flush();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var created = service.create(admin, new CreateBusinessRequest(key, 10, true)).business();
        long id = Long.parseLong(created.id());
        assertEquals(0L, created.version());
        assertEquals(0L, created.courseCount());
        var business = em.find(Business.class, id);
        var course = new Course(business, org, new CreateCourseRequest(created.id(), key, org.getId().toString(),
                "기존 과정", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31), null, List.of()));
        // 보관 여부와 무관하게 사용 중 과정으로 집계해야 한다.
        ReflectionTestUtils.setField(course, "deletedAt", Instant.parse("2026-11-18T00:00:00Z"));
        em.persist(course);
        em.flush();
        long courseId = course.getId();
        assertTrue(options.businesses(admin).items().stream().anyMatch(item -> item.id().equals(created.id())));
        var hidden = service.update(admin, created.id(), new UpdateBusinessRequest(0L, key + " 수정", 2, false)).business();
        assertEquals(1L, hidden.version());
        assertEquals(1L, hidden.courseCount());
        em.clear();
        var stored = em.find(Business.class, id);
        assertFalse(stored.isActive());
        assertEquals(2, stored.getSortOrder());
        assertEquals(key + " 수정", stored.getName());
        assertEquals(id, em.find(Course.class, courseId).getBusiness().getId());
        assertFalse(options.businesses(admin).items().stream().anyMatch(item -> item.id().equals(created.id())));
        var listed = service.list(admin, "inactive").items().stream()
                .filter(item -> item.id().equals(created.id())).findFirst().orElseThrow();
        assertEquals(1L, listed.courseCount());
        assertEquals(1L, listed.version());
        var restored = service.update(admin, created.id(), new UpdateBusinessRequest(1L, key + " 수정", 2, true)).business();
        assertEquals(2L, restored.version());
        var same = service.update(admin, created.id(), new UpdateBusinessRequest(2L, key + " 수정", 2, true)).business();
        assertEquals(2L, same.version());
        em.flush();
        em.clear();
        assertTrue(options.businesses(admin).items().stream().anyMatch(item -> item.id().equals(created.id())));
        assertEquals(3L, em.createQuery("select count(a) from AuditLog a where a.targetType = 'BUSINESS' and a.targetId = :id",
                Long.class).setParameter("id", id).getSingleResult());
        var audit = em.createQuery("select a.afterData from AuditLog a where a.targetType = 'BUSINESS' and a.targetId = :id",
                String.class).setParameter("id", id).getResultList();
        assertTrue(audit.stream().allMatch(value -> value.contains("ADMIN")));
        assertEquals(2L, em.find(Business.class, id).getVersion());
    }
}

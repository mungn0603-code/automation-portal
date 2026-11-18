package com.team1.portal.domain.organization;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.dto.CreateAreaRequest;
import com.team1.portal.domain.organization.dto.UpdateAreaRequest;
import com.team1.portal.domain.organization.dto.OptionQuery;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.service.AreaManagementService;
import com.team1.portal.domain.organization.service.OptionService;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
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
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class AreaManagementPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private AreaManagementService service;

    @Autowired
    private OptionService options;

    // 이름·숨김·열람 설정 변경은 코드를 유지하며 과정 중복 집계와 연결 손실을 막는다.
    @Test
    void preservesCodeAndReferencesAndCountsEachCourseOnce() {
        String key = "area-" + UUID.randomUUID();
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        var business = new Business(key, 0, true);
        var org = new OrgUnit(key, 0, true, false);
        em.persist(actor);
        em.persist(business);
        em.persist(org);
        em.flush();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var created = service.create(admin, new CreateAreaRequest(key, 10, true, false)).area();
        String id = created.id();
        var area = em.find(Area.class, Long.valueOf(id));
        String originalCode = created.code();
        assertTrue(originalCode.startsWith("AREA-"));
        assertEquals(0L, created.version());
        var member = new User(key + "-member@example.com", "기존 담당자", UserStatus.INACTIVE, org);
        em.persist(member);
        em.persist(new UserArea(member, area));
        var course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), key,
                org.getId().toString(), key, LocalDate.of(2027, 1, 4), LocalDate.of(2027, 3, 31), null, List.of()));
        ReflectionTestUtils.setField(course, "deletedAt", Instant.parse("2026-11-18T00:00:00Z"));
        em.persist(course);
        em.persist(new CourseAssignee(course, area, member));
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(business.getId().toString(), id,
                "AREA-MGMT", "기존 업무", null, ReferenceType.COURSE_START, 0, null, null, null, null, null,
                false, 0, List.of(), List.of()));
        em.persist(template);
        var task = new Task(course, template, 0, null, 0,
                new BusinessDayCalculator().calculate(course.getStartDate(), 0, Set.of()));
        em.persist(task);
        em.flush();
        var hidden = service.update(admin, id, new UpdateAreaRequest(0L, key + " 수정", 2, false, true)).area();
        assertEquals(1L, hidden.version());
        assertEquals(originalCode, hidden.code());
        assertEquals(1L, hidden.courseCount());
        assertEquals(1L, hidden.userCount());
        assertTrue(hidden.isInUse());
        assertTrue(hidden.allowCrossAreaView());
        em.clear();
        assertEquals(Long.valueOf(id), em.find(Task.class, task.getId()).getArea().getId());
        assertEquals(Long.valueOf(id), em.find(TaskTemplate.class, template.getId()).getArea().getId());
        assertEquals(1L, em.createQuery("select count(u) from UserArea u where u.user.id = :user and u.area.id = :area",
                Long.class).setParameter("user", member.getId()).setParameter("area", Long.valueOf(id)).getSingleResult());
        assertEquals(1L, em.createQuery("select count(c) from CourseAssignee c where c.course.id = :course and c.area.id = :area",
                Long.class).setParameter("course", course.getId()).setParameter("area", Long.valueOf(id)).getSingleResult());
        var query = new OptionQuery(business.getId().toString(), "registration", null);
        assertFalse(options.areas(admin, query).items().stream().anyMatch(item -> item.id().equals(id)));
        assertFalse(options.userAreas(admin).items().stream().anyMatch(item -> item.id().equals(id)));
        var shown = service.update(admin, id, new UpdateAreaRequest(1L, key + " 수정", 2, true, true)).area();
        assertEquals(2L, shown.version());
        assertEquals(2L, service.update(admin, id, new UpdateAreaRequest(2L, key + " 수정", 2, true, true)).area().version());
        em.clear();
        assertTrue(options.areas(admin, query).items().stream().anyMatch(item -> item.id().equals(id)));
        assertEquals(originalCode, em.find(Area.class, Long.valueOf(id)).getCode());
        assertEquals(3L, em.createQuery("select count(a) from AuditLog a where a.targetType = 'AREA' and a.targetId = :id",
                Long.class).setParameter("id", Long.valueOf(id)).getSingleResult());
        var leaderArea = new Area("role-" + UUID.randomUUID(), key + " 리더 범위", 30, false, false);
        em.persist(leaderArea);
        em.persist(new UserRole(em.find(User.class, actor.getId()), UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                em.find(OrgUnit.class, org.getId()), LeaderType.AREA, null, leaderArea));
        em.flush();
        var used = service.list(admin, "inactive").items().stream()
                .filter(item -> item.id().equals(leaderArea.getId().toString())).findFirst().orElseThrow();
        assertEquals(0L, used.courseCount());
        assertEquals(0L, used.userCount());
        assertTrue(used.isInUse());
    }
}

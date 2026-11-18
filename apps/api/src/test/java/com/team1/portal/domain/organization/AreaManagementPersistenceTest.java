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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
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

    // 다섯 종류의 직접 참조는 비활성·보관 상태여도 각각 삭제를 막는다.
    @ParameterizedTest
    @ValueSource(strings = {"USER_AREA", "ROLE", "ASSIGNMENT", "TEMPLATE", "TASK"})
    void rejectsEachReferenceWithoutRemovingHistoricalRows(String kind) {
        String key = "area-use-" + UUID.randomUUID();
        var area = new Area(key, key, 0, false, false);
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        var member = new User(key + "-member@example.com", "비활성 사용자", UserStatus.INACTIVE, null);
        var business = new Business(key, 0, true);
        var org = new OrgUnit(key, 0, true, false);
        em.persist(area);
        em.persist(actor);
        em.persist(member);
        em.persist(business);
        em.persist(org);
        if (kind.equals("USER_AREA")) {
            em.persist(new UserArea(member, area));
        } else if (kind.equals("ROLE")) {
            em.persist(new UserRole(member, UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                    org, LeaderType.AREA, null, area));
        } else {
            var course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), key,
                    org.getId().toString(), key, LocalDate.of(2027, 1, 4), LocalDate.of(2027, 3, 31), null, List.of()));
            ReflectionTestUtils.setField(course, "deletedAt", Instant.parse("2026-11-18T00:00:00Z"));
            em.persist(course);
            if (kind.equals("ASSIGNMENT")) {
                em.persist(new CourseAssignee(course, area, member));
            } else {
                // 업무 참조는 템플릿 참조와 독립적으로 검사하도록 다른 영역의 템플릿을 사용한다.
                var templateArea = area;
                if (kind.equals("TASK")) {
                    templateArea = new Area("source-" + UUID.randomUUID(), key + " 원본", 1, true, false);
                    em.persist(templateArea);
                }
                var template = new TaskTemplate(business, templateArea, new CreateTemplateRequest(
                        business.getId().toString(), templateArea.getId().toString(), "AREA-DELETE", key,
                        null, ReferenceType.COURSE_START, 0, null, null, null, null, null,
                        false, 0, List.of(), List.of()));
                em.persist(template);
                if (kind.equals("TASK")) {
                    var task = new Task(course, template, 0, null, 0,
                            new BusinessDayCalculator().calculate(course.getStartDate(), 0, Set.of()));
                    em.persist(task);
                    em.flush();
                    em.createNativeQuery("update tasks set area_id = :area where id = :task")
                            .setParameter("area", area.getId()).setParameter("task", task.getId()).executeUpdate();
                }
            }
        }
        em.flush();
        var admin = admin(actor);
        var listed = service.list(admin, "inactive").items().stream()
                .filter(item -> item.id().equals(area.getId().toString())).findFirst().orElseThrow();
        assertTrue(listed.isInUse());
        assertEquals(kind.equals("USER_AREA") ? 1L : 0L, listed.userCount());
        assertEquals(kind.equals("ASSIGNMENT") || kind.equals("TASK") ? 1L : 0L, listed.courseCount());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.delete(admin, area.getId().toString(), 0L)).getErrorCode());
        assertNotNull(em.find(Area.class, area.getId()));
        assertEquals(0L, em.createQuery(
                "select count(a) from AuditLog a where a.targetType = 'AREA' and a.targetId = :id", Long.class)
                .setParameter("id", area.getId()).getSingleResult());
    }

    // 활성·숨김 미사용 영역을 삭제해도 감사는 유지되고 같은 이름으로 재등록할 수 있다.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void deletesUnusedAreaAndAllowsNameReuseWithoutLosingAudit(boolean active) {
        String key = "area-delete-" + UUID.randomUUID();
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        var area = new Area(key, key, 0, active, false);
        em.persist(actor);
        em.persist(area);
        em.flush();
        long id = area.getId();
        var admin = admin(actor);
        var result = service.delete(admin, Long.toString(id), 0L);
        em.clear();
        assertEquals(Long.toString(id), result.areaId());
        assertNull(em.find(Area.class, id));
        var audit = em.createQuery(
                "select a from AuditLog a where a.targetType = 'AREA' and a.targetId = :id",
                com.team1.portal.domain.audit.entity.AuditLog.class).setParameter("id", id).getSingleResult();
        assertEquals("AREA_DELETE", audit.getAction());
        assertTrue(audit.getBeforeData().contains(key));
        assertTrue(audit.getAfterData().contains("ADMIN"));
        var created = service.create(admin, new CreateAreaRequest(key, 0, true, false)).area();
        assertNotEquals(result.areaId(), created.id());
        assertNotEquals(key, created.code());
    }

    // 실제 저장된 관리자 ID를 감사에 사용할 인증 정보를 만든다.
    private AuthResponse.UserInfo admin(User actor) {
        return new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }
}

package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CourseAssignmentPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private CourseAssignmentService service;

    @Autowired
    private Clock clock;

    // 실제 DB의 비활성 공동 담당도 유지하며 읽기만으로 과정·배정 버전을 바꾸지 않음
    @Test
    void readsCurrentJointAssignmentsWithoutChangingStoredRows() {
        String key = UUID.randomUUID().toString();
        var business = new Business("배정 조회 " + key, 0, true);
        var org = new OrgUnit("배정 조회 조직 " + key, 0, true, false);
        var area = new Area("assign-" + key, "배정 조회 영역 " + key, 0, true, false);
        var active = new User(key + "a@example.com", "정상 담당", UserStatus.ACTIVE, org);
        var inactive = new User(key + "b@example.com", "비활성 담당", UserStatus.INACTIVE, org);
        em.persist(business);
        em.persist(org);
        em.persist(area);
        em.persist(active);
        em.persist(inactive);
        em.flush();
        LocalDate today = LocalDate.now(clock);
        var course = new Course(business, org, new CreateCourseRequest(business.getId().toString(),
                "assign-" + key, org.getId().toString(), "조회 과정", today, today.plusDays(30), null, List.of()));
        em.persist(course);
        em.flush();
        em.persist(new CourseAssignee(course, area, inactive));
        em.persist(new CourseAssignee(course, area, active));
        em.flush();
        var orgInfo = new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
        var leader = new AuthResponse.UserInfo(active.getId().toString(), active.getEmail(), "리더", UserStatus.ACTIVE,
                orgInfo, List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                LeaderType.ORG_UNIT, null, orgInfo)));
        em.clear();
        var result = service.context(leader, course.getId().toString());

        assertEquals(0, result.course().version());
        assertTrue(result.permissions().canReplaceAssignments());
        assertEquals(List.of(active.getId().toString(), inactive.getId().toString()),
                result.course().assignees().getFirst().userIds());
        assertEquals(UserStatus.INACTIVE, result.course().assignees().getFirst().users().getLast().status());
        assertEquals(org.getName(), result.course().orgUnitName());
        assertEquals(area.getName(), result.course().assignees().getFirst().areaName());
        assertEquals(inactive.getEmail(), result.course().assignees().getFirst().users().getLast().email());
        em.flush();
        em.clear();
        assertEquals(0, em.find(Course.class, course.getId()).getVersion());
        assertEquals(2L, em.createQuery("select count(a) from CourseAssignee a where a.course.id = :id", Long.class)
                .setParameter("id", course.getId()).getSingleResult());
    }
}

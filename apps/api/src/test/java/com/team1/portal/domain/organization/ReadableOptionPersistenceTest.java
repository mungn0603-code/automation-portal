package com.team1.portal.domain.organization;

import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.dto.OptionQuery;
import com.team1.portal.domain.organization.entity.*;
import com.team1.portal.domain.organization.service.OptionService;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class ReadableOptionPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private OptionService options;

    @Autowired
    private AuthUserService auth;

    // 실제 사업·배정·역할 범위와 빈 과정·비활성 참조·보관 제외·등록용 기본값을 검증한다.
    @ParameterizedTest
    @CsvSource({"ASSIGNEE,false,false", "ASSIGNEE,true,true", "AREA,false,true",
            "ORG,false,true", "VIEWER,false,false", "ADMIN,false,true"})
    void keepsReadScopeSeparateFromRegistration(String kind, boolean cross, boolean seesInactiveArea) {
        String key = "opt-" + UUID.randomUUID();
        var business = new Business(key, 0, true);
        var secondBusiness = new Business(key + "2", 1, true);
        var own = new OrgUnit(key + "own", 0, true, false);
        var other = new OrgUnit(key + "other", 1, false, false);
        var closed = new OrgUnit(key + "closed", 2, true, true);
        var archived = new OrgUnit(key + "archived", 3, true, false);
        var outside = new OrgUnit(key + "outside", 4, true, false);
        var mine = new Area(key + "m", key + "m", 0, true, cross);
        var inactive = new Area(key + "i", key + "i", 1, false, false);
        for (var entity : List.of(business, secondBusiness, own, other, closed, archived, outside, mine, inactive)) {
            em.persist(entity);
        }
        var user = new User(key + "@example.com", key, UserStatus.ACTIVE, own);
        em.persist(user);
        em.persist(new UserArea(user, mine));
        var role = switch (kind) {
            case "ASSIGNEE" -> new UserRole(user, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, own, null, null);
            case "AREA" -> new UserRole(user, UserRoleType.LEADER, RoleScopeType.ORG_UNIT, own, LeaderType.AREA, null, mine);
            case "ORG" -> new UserRole(user, UserRoleType.LEADER, RoleScopeType.ORG_UNIT, own, LeaderType.ORG_UNIT, null);
            case "VIEWER" -> new UserRole(user, UserRoleType.VIEWER, RoleScopeType.ALL, null, null, ViewerTargetRole.ASSIGNEE);
            default -> new UserRole(user, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null);
        };
        em.persist(role);
        var assigned = course(business, own, key + "1");
        course(business, other, key + "2");
        course(business, closed, key + "3");
        var hidden = course(business, archived, key + "4");
        ReflectionTestUtils.setField(hidden, "deletedAt", Instant.now());
        course(secondBusiness, outside, key + "5");
        em.persist(new CourseAssignee(assigned, mine, user));
        em.persist(new CourseAssignee(hidden, mine, user));
        em.flush();
        em.clear();
        var current = auth.currentUser(user.getId()).user();
        var read = new OptionQuery(business.getId().toString(), "read", "all");
        var actualOrgs = options.orgUnits(current, read).items().stream().map(item -> item.id()).toList();
        var expectedOrgs = switch (kind) {
            case "ASSIGNEE" -> List.of(own.getId().toString());
            case "ORG" -> List.of(own.getId().toString(), closed.getId().toString());
            case "VIEWER" -> List.of(own.getId().toString(), other.getId().toString());
            default -> List.of(own.getId().toString(), other.getId().toString(), closed.getId().toString());
        };
        assertEquals(expectedOrgs, actualOrgs);
        var actualAreas = options.areas(current, read).items().stream().map(item -> item.id()).toList();
        assertTrue(actualAreas.contains(mine.getId().toString()));
        assertEquals(seesInactiveArea, actualAreas.contains(inactive.getId().toString()));
        var mineOnly = new OptionQuery(business.getId().toString(), "read", "mine");
        assertEquals(List.of(own.getId().toString()), options.orgUnits(current, mineOnly).items().stream()
                .map(item -> item.id()).toList());
        assertEquals(List.of(mine.getId().toString()), options.areas(current, mineOnly).items().stream()
                .map(item -> item.id()).toList());
        if ("ADMIN".equals(kind)) {
            var registration = new OptionQuery(business.getId().toString(), null, null);
            var registrationOrgs = options.orgUnits(current, registration).items().stream().map(item -> item.id()).toList();
            assertTrue(registrationOrgs.contains(own.getId().toString()));
            assertTrue(registrationOrgs.contains(archived.getId().toString()));
            assertTrue(registrationOrgs.contains(outside.getId().toString()));
            assertFalse(registrationOrgs.contains(other.getId().toString()));
            assertFalse(registrationOrgs.contains(closed.getId().toString()));
            assertFalse(options.areas(current, registration).items().stream()
                    .anyMatch(item -> item.id().equals(inactive.getId().toString())));
        }
    }

    // 업무가 없는 종료 과정도 조회 범위의 기준으로 저장한다.
    private Course course(Business business, OrgUnit org, String key) {
        var course = new Course(business, org, new CreateCourseRequest(
                business.getId().toString(), key, org.getId().toString(), key,
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 2), 10, List.of()));
        em.persist(course);
        return course;
    }
}

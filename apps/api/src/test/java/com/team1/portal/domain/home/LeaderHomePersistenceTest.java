package com.team1.portal.domain.home;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.home.dto.LeaderHomeQuery;
import com.team1.portal.domain.home.service.LeaderHomeService;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class LeaderHomePersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private LeaderHomeService service;

    @Autowired
    private Clock clock;

    private Business business;
    private OrgUnit org;
    private Area mine;
    private Area other;
    private LocalDate today;
    private String key;

    // 자기 조직의 타 영역·다른 조직·폐쇄 조직과 집계 제외 대상을 준비한다.
    @BeforeEach
    void setUp() {
        key = "leader-home-" + UUID.randomUUID();
        today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        business = new Business(key, 0, true);
        org = new OrgUnit(key, 0, true, false);
        mine = new Area(key + "m", "내 영역 " + key, 0, true, true);
        other = new Area(key + "o", "다른 영역 " + key, 1, true, false);
        for (var entity : List.of(business, org, mine, other)) {
            em.persist(entity);
        }
        var own = course("자기 조직");
        var external = course("다른 조직");
        var externalOrg = new OrgUnit(key + "ext", 1, true, false);
        em.persist(externalOrg);
        ReflectionTestUtils.setField(external, "orgUnit", externalOrg);
        for (var target : List.of(own, external)) {
            task(target, mine, "TODO", ReferenceType.COURSE_START, false);
            task(target, other, "TODO", ReferenceType.COURSE_START, false);
            task(target, mine, "DONE", ReferenceType.COURSE_START, false);
            task(target, other, "DONE", ReferenceType.COURSE_START, false);
        }
        var closed = course("폐쇄 조직");
        var closedOrg = new OrgUnit(key + "closed", 2, true, true);
        em.persist(closedOrg);
        ReflectionTestUtils.setField(closed, "orgUnit", closedOrg);
        task(closed, other, "DONE", ReferenceType.COURSE_START, false);
        var archived = course("보관");
        ReflectionTestUtils.setField(archived, "deletedAt", clock.instant());
        task(archived, mine, "DONE", ReferenceType.COURSE_START, false);
        task(own, mine, "DONE", ReferenceType.COURSE_START, true);
        task(own, mine, "DONE", ReferenceType.ALWAYS, false);
        task(own, mine, "REVIEWED", ReferenceType.COURSE_START, false);
        var noReview = task(own, mine, "DONE", ReferenceType.COURSE_START, false);
        ReflectionTestUtils.setField(noReview, "requiresReviewSnapshot", false);
        em.flush();
        em.clear();
    }

    // 열람·확인 범위 차이와 폐쇄 조직 예외·다중 역할·페이지 전체 건수를 검증한다.
    @ParameterizedTest
    @CsvSource({"AREA,false,3,3", "ORG_UNIT,false,2,3", "AREA,true,3,3"})
    void separatesVisibleAlertsFromReviewableTasks(LeaderType type, boolean viewer, long alerts, long reviews) {
        var orgInfo = new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
        var areaInfo = new AuthResponse.AreaInfo(mine.getId().toString(), mine.getName(), true);
        var roles = new java.util.ArrayList<AuthResponse.RoleInfo>();
        roles.add(new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, type, null,
                type == LeaderType.ORG_UNIT ? orgInfo : null, type == LeaderType.AREA ? areaInfo : null));
        if (viewer) {
            roles.add(new AuthResponse.RoleInfo(UserRoleType.VIEWER, RoleScopeType.ALL, null, ViewerTargetRole.ADMIN, null));
        }
        var user = new AuthResponse.UserInfo("999999", "leader@example.com", "리더", UserStatus.ACTIVE,
                orgInfo, List.of(areaInfo), roles);
        var result = service.get(user, new LeaderHomeQuery(business.getId().toString(), 0, 1, 0, 1));
        assertEquals(alerts, result.alerts().totalElements());
        assertEquals(alerts, result.summary().dueSoonCount());
        assertEquals(reviews, result.summary().pendingReviewCount());
        assertEquals(reviews, result.pendingReviews().totalElements());
        assertEquals(1, result.alerts().items().size());
        assertEquals(1, result.pendingReviews().items().size());
        assertEquals("DONE", result.pendingReviews().items().getFirst().status());
        assertTrue(result.pendingReviews().items().getFirst().requiresReview());
    }

    // 종료일이 지나도 조회·업무 집계에 남는 과정을 저장한다.
    private Course course(String name) {
        var course = new Course(business, org, new CreateCourseRequest(
                business.getId().toString(), key + name, org.getId().toString(), name,
                today.minusDays(10), today.minusDays(1), 10, List.of()
        ));
        em.persist(course);
        return course;
    }

    // 스냅샷의 상태·상시·대체 여부가 집계 조건에 반영되는 업무를 저장한다.
    private Task task(Course course, Area area, String status, ReferenceType type, boolean superseded) {
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), UUID.randomUUID().toString(), "홈 검증", null,
                type, type == ReferenceType.ALWAYS ? null : 0, null, null, null, null, null,
                true, 0, List.of(), List.of()
        ));
        em.persist(template);
        var deadline = type == ReferenceType.ALWAYS ? null
                : new DeadlineResult(today, today, Set.of(), 0, List.of());
        var task = new Task(course, template, 0, null, type == ReferenceType.ALWAYS ? null : 0, deadline);
        ReflectionTestUtils.setField(task, "status", status);
        ReflectionTestUtils.setField(task, "superseded", superseded);
        em.persist(task);
        return task;
    }
}

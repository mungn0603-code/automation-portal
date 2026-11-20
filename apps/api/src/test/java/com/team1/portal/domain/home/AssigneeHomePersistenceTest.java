package com.team1.portal.domain.home;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.home.dto.AssigneeHomeQuery;
import com.team1.portal.domain.home.service.AssigneeHomeService;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class AssigneeHomePersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private AssigneeHomeService service;

    @Autowired
    private Clock clock;

    private Business business;
    private OrgUnit org;
    private Area mine;
    private Area other;
    private User user;
    private Course assigned;
    private LocalDate today;
    private String key;
    private long nextTaskId;

    // 공동 담당·다른 영역·미배정 과정·보관·대체·상시 업무를 실제 DB에 준비한다.
    @BeforeEach
    void setUp() {
        key = "home-" + UUID.randomUUID();
        today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        business = new Business(key, 0, true);
        org = new OrgUnit(key, 0, true, false);
        mine = new Area(key + "m", "내 영역 " + key, 0, true, true);
        other = new Area(key + "o", "다른 영역 " + key, 1, true, false);
        for (var entity : List.of(business, org, mine, other)) {
            em.persist(entity);
        }
        user = new User(key + "@example.com", "담당자", UserStatus.ACTIVE, org);
        var colleague = new User(key + "2@example.com", "공동 담당", UserStatus.ACTIVE, org);
        em.persist(user);
        em.persist(colleague);
        assigned = course("배정 과정");
        em.persist(new CourseAssignee(assigned, mine, user));
        em.persist(new CourseAssignee(assigned, mine, colleague));
        em.persist(new CourseAssignee(assigned, other, colleague));
        nextTaskId = task(assigned, mine, "TODO", ReferenceType.COURSE_START, false).getId();
        task(assigned, mine, "TODO", ReferenceType.COURSE_START, false);
        task(assigned, mine, "DONE", ReferenceType.COURSE_START, false);
        task(assigned, mine, "REVIEWED", ReferenceType.COURSE_START, false);
        task(assigned, other, "TODO", ReferenceType.COURSE_START, false);
        task(assigned, mine, "TODO", ReferenceType.ALWAYS, false);
        task(assigned, mine, "TODO", ReferenceType.COURSE_START, true);
        task(course("미배정 과정"), mine, "TODO", ReferenceType.COURSE_START, false);
        var archived = course("보관 과정");
        ReflectionTestUtils.setField(archived, "deletedAt", Instant.now(clock));
        em.persist(new CourseAssignee(archived, mine, user));
        task(archived, mine, "TODO", ReferenceType.COURSE_START, false);
        var empty = course("업무 없는 배정 과정");
        em.persist(new CourseAssignee(empty, mine, user));
        var differentArea = course("다른 영역에 배정된 과정");
        em.persist(new CourseAssignee(differentArea, other, user));
        task(differentArea, mine, "TODO", ReferenceType.COURSE_START, false);
        em.flush();
        em.clear();
    }

    // 권한을 집계 전에 적용하고 공동 담당 중복·과정마다 다른 배정 영역·다음 업무 동률을 함께 검증한다.
    @ParameterizedTest
    @CsvSource({"mine,true,4,0", "all,true,5,2", "all,false,4,0"})
    void aggregatesOnlyVisibleAssignedWork(String scope, boolean crossArea, int total, int otherCount) {
        var orgInfo = new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
        var current = new AuthResponse.UserInfo(user.getId().toString(), user.getEmail(), user.getName(),
                UserStatus.ACTIVE, orgInfo,
                List.of(new AuthResponse.AreaInfo(mine.getId().toString(), mine.getName(), crossArea)),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, orgInfo)));
        var query = new AssigneeHomeQuery(business.getId().toString(), scope, today, null,
                null, "deadline", 0, 1, 0, 1);
        var result = service.get(current, query);

        assertEquals(2, result.summary().todayCount());
        assertEquals(2, result.alerts().totalElements());
        assertEquals(1, result.alerts().items().size());
        assertEquals(2, result.alerts().items().getFirst().assignees().size());
        assertEquals(2, result.dayTasks().mineCount());
        assertEquals(otherCount, result.dayTasks().otherCount());
        assertEquals(2 + otherCount, result.calendar().getFirst().incompleteCount());
        assertEquals(3, result.courses().totalElements());
        assertEquals(3, result.courses().totalPages());
        var item = result.courses().items().getFirst();
        assertEquals(assigned.getId().toString(), item.course().id());
        assertTrue(item.course().isReadOnly());
        assertEquals(total, item.totalCount());
        assertEquals(2, item.completedCount());
        assertEquals(Long.toString(nextTaskId), item.nextTask().id());
        assertEquals(org.getId().toString(), item.nextTask().orgUnitId());
        assertFalse(item.nextTask().canReviewInArea());
        assertFalse(item.nextTask().canReview());
        assertEquals(crossArea && "all".equals(scope) ? 2 : 1, item.course().assignees().size());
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

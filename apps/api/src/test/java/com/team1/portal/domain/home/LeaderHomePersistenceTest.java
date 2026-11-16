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
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.course.entity.CourseAssignee;
import org.junit.jupiter.api.Test;
import java.time.Instant;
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
    private User actor;
    private long ownCourseId;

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
        actor = new User(key + "@example.com", "완료 담당자", UserStatus.ACTIVE, org);
        var colleague = new User(key + "2@example.com", "공동 담당자", UserStatus.ACTIVE, org);
        em.persist(actor);
        em.persist(colleague);
        var own = course("자기 조직");
        ownCourseId = own.getId();
        em.persist(new CourseAssignee(own, mine, actor));
        em.persist(new CourseAssignee(own, mine, colleague));
        em.persist(new CourseAssignee(own, other, colleague));
        var empty = course("업무 없는 진행 과정");
        ReflectionTestUtils.setField(empty, "startDate", today);
        ReflectionTestUtils.setField(empty, "endDate", today);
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
        task(own, mine, "TODO", ReferenceType.COURSE_START, true);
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
        var result = service.get(user, new LeaderHomeQuery(
                business.getId().toString(), 0, 1, 0, 1, null, null, null, null, null, null
        ));
        assertEquals(alerts, result.alerts().totalElements());
        assertEquals(alerts, result.summary().dueSoonCount());
        assertEquals(reviews, result.summary().pendingReviewCount());
        assertEquals(reviews, result.pendingReviews().totalElements());
        assertEquals(1, result.alerts().items().size());
        assertEquals(1, result.pendingReviews().items().size());
        assertEquals("DONE", result.pendingReviews().items().getFirst().status());
        assertTrue(result.pendingReviews().items().getFirst().requiresReview());
        assertTrue(result.pendingReviews().items().getFirst().canReview());
        assertEquals(org.getId().toString(), result.pendingReviews().items().getFirst().orgUnitId());
        assertFalse(result.alerts().items().getFirst().canReview());
        assertTrue(result.records().items().stream().allMatch(record ->
                record.canReview() == record.task().canReview()
                        && record.orgUnitId().equals(record.task().orgUnitId())
                        && record.orgUnitClosed() == record.task().orgUnitClosed()));
        assertEquals(1, result.activeCourseCount());
        assertEquals(type == LeaderType.AREA ? 4 : 3, result.courses().totalElements());
        assertEquals(type == LeaderType.AREA ? 6 : 5, result.records().totalElements());
        var own = result.courses().items().stream()
                .filter(item -> item.course().id().equals(Long.toString(ownCourseId))).findFirst().orElseThrow();
        var ownArea = own.areas().stream().filter(area -> area.areaId().equals(mine.getId().toString()))
                .findFirst().orElseThrow();
        assertEquals(4, ownArea.totalCount());
        assertEquals(3, ownArea.completedCount());
        assertEquals(2, own.course().assignees().getFirst().users().size());
        var otherArea = own.areas().stream().filter(area -> area.areaId().equals(other.getId().toString()))
                .findFirst().orElseThrow();
        assertEquals(type == LeaderType.ORG_UNIT, otherArea.canReview());
        var empty = result.courses().items().stream().filter(item -> item.course().name().equals("업무 없는 진행 과정"))
                .findFirst().orElseThrow();
        assertNull(empty.nextTask());
        assertTrue(empty.areas().stream().allMatch(area -> area.totalCount() == 0));
        assertTrue(result.records().items().stream().allMatch(record -> record.task().completedBy() != null));
    }

    // 완료 취소·재완료·동일 시각 정렬과 과정 필터가 처리 기록을 줄이지 않는지 검증한다.
    @Test
    void recordsOnlyCurrentCompletionAndKeepsIndependentPages() {
        var own = em.find(Course.class, ownCourseId);
        Instant future = clock.instant().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var first = task(own, em.find(Area.class, mine.getId()), "DONE", ReferenceType.COURSE_START,
                false, future.plusSeconds(10));
        var old = em.createQuery("select a from TaskAction a where a.taskId = :id", TaskAction.class)
                .setParameter("id", first.getId()).getSingleResult();
        em.persist(TaskAction.cancel(old, actor.getId(), UserRoleType.ADMIN,
                new CancelTaskRequest(0L, UUID.randomUUID(), old.getId().toString(), null), null, future.plusSeconds(20)));
        em.persist(new TaskAction(first.getId(), actor.getId(), UserRoleType.ASSIGNEE,
                new CompleteTaskRequest(0L, UUID.randomUUID(), "재완료 메모"), "{}", future));
        var second = task(own, em.find(Area.class, mine.getId()), "DONE", ReferenceType.COURSE_START,
                false, future);
        em.flush();
        em.clear();
        var orgInfo = new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
        var user = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, orgInfo, List.of(), List.of(new AuthResponse.RoleInfo(
                        UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.ORG_UNIT, null, orgInfo
                )));
        var result = service.get(user, new LeaderHomeQuery(
                business.getId().toString(), null, null, null, null, "999999999", "name", 0, 1, 0, 1
        ));
        assertEquals(0, result.courses().totalElements());
        assertEquals(1, result.activeCourseCount());
        assertEquals(7, result.records().totalElements());
        assertEquals(second.getId().toString(), result.records().items().getFirst().task().id());
        var nextPage = service.get(user, new LeaderHomeQuery(
                business.getId().toString(), null, null, null, null, null, null, null, null, 1, 1
        ));
        var record = nextPage.records().items().getFirst();
        assertEquals(first.getId().toString(), record.task().id());
        assertEquals("재완료 메모", record.completionMemo());
        assertEquals(future, record.task().completedAt());
        assertTrue(record.canReview());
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
        return task(course, area, status, type, superseded, clock.instant());
    }

    // 수정 불가인 완료 시각을 생성 시 지정해 동시각 정렬과 취소된 이력을 준비한다.
    private Task task(
            Course course, Area area, String status, ReferenceType type, boolean superseded,
            Instant completedAt // DB에 처음 저장할 완료 시각
    ) {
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
        if (!"TODO".equals(status)) {
            em.persist(new TaskAction(task.getId(), actor.getId(), UserRoleType.ASSIGNEE,
                    new CompleteTaskRequest(0L, UUID.randomUUID(), "완료 " + task.getId()), "{}", completedAt));
        }
        return task;
    }
}

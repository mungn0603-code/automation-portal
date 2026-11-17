package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.calendar.service.MonthlyCycle;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.dto.TaskActionQuery;
import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

@SpringBootTest
@Transactional
public abstract class TaskListPersistenceSupport {

    @Autowired
    protected EntityManager entityManager;

    @Autowired
    protected TaskReadService service;

    @Autowired
    protected TaskCompletionService completion;

    @Autowired
    protected TaskReviewService review;

    @Autowired
    protected TaskCancellationService cancellation;

    @Autowired
    protected com.team1.portal.domain.task.repository.TaskActionRepository actions;

    @Autowired
    protected AuthUserService authUsers;

    @MockitoBean
    protected Clock clock;

    protected static final Instant FIXED_TIME = Instant.parse("2027-04-01T00:00:00Z");

    protected Business business;
    protected OrgUnit ownOrg;
    protected Area ownArea;
    protected User actor;
    protected final List<Task> normalTasks = new ArrayList<>();
    protected final List<Task> excludedTasks = new ArrayList<>();
    protected final Set<Long> assignedTaskIds = new java.util.HashSet<>();

    // 전용 사업의 JPA 데이터만 생성하고 테스트 종료 시 트랜잭션으로 롤백
    @BeforeEach
    protected void setUp() {
        when(clock.instant()).thenReturn(FIXED_TIME);
        String key = UUID.randomUUID().toString();
        business = persist(new Business("목록 권한 " + key, 0, true));
        ownOrg = persist(new OrgUnit("자기 조직 " + key, 0, true, false));
        var otherOrg = persist(new OrgUnit("다른 조직 " + key, 0, true, false));
        var closedOrg = persist(new OrgUnit("폐쇄 조직 " + key, 0, true, true));
        ownArea = persist(new Area("A-" + key, "지정 영역", 0, true, false));
        var crossArea = persist(new Area("B-" + key, "다른 영역", 1, true, true));
        actor = persist(new User(key + "@example.com", "조회 사용자", UserStatus.ACTIVE, ownOrg));
        var coAssignee = persist(new User("co-" + key + "@example.com", "공동 담당", UserStatus.ACTIVE, ownOrg));
        for (var org : List.of(ownOrg, otherOrg, closedOrg)) {
            var course = course(org, key + "-" + org.getId());
            normalTasks.add(task(course, ownArea, "일반", ReferenceType.COURSE_START));
            normalTasks.add(task(course, crossArea, "교차", ReferenceType.COURSE_START));
            normalTasks.add(task(course, ownArea, "상시", ReferenceType.ALWAYS));
            if (org == ownOrg || org == closedOrg) {
                persist(new CourseAssignee(course, ownArea, actor));
                persist(new CourseAssignee(course, ownArea, coAssignee));
                normalTasks.stream().filter(value -> value.getCourse() == course && value.getArea() == ownArea)
                        .forEach(value -> assignedTaskIds.add(value.getId()));
            }
        }
        var archived = course(ownOrg, key + "-archived");
        ReflectionTestUtils.setField(archived, "deletedAt", Instant.parse("2020-04-01T00:00:00Z"));
        excludedTasks.add(task(archived, ownArea, "보관", ReferenceType.COURSE_START));
        var superseded = task(normalTasks.getFirst().getCourse(), ownArea, "대체", ReferenceType.COURSE_START);
        ReflectionTestUtils.setField(superseded, "superseded", true);
        excludedTasks.add(superseded);
        entityManager.flush();
        entityManager.clear();
    }

    // 현재 배정 담당자의 완료와 조직 리더의 확인을 실제 서비스로 준비
    protected TaskResponse.TaskInfo prepareReviewedTask() {
        var task = entityManager.find(Task.class, normalTasks.getFirst().getId());
        ReflectionTestUtils.setField(task, "requiresReviewSnapshot", true);
        entityManager.flush();
        var assignee = user(role(UserRoleType.ASSIGNEE, null, null, ownOrg));
        var done = completion.complete(assignee, task.getId().toString(),
                new CompleteTaskRequest(task.getVersion(), UUID.randomUUID(), null)).task();
        return review.review(user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null, ownOrg)),
                task.getId().toString(), new ReviewTaskRequest(done.version(), UUID.randomUUID(), null)).task();
    }

    // 현재 일정의 짧아진 기간에 있는 다른 업무와 옛 완료 업무의 충돌 검증
    protected void assertMonthlySiblingPreserved(boolean completedSibling) {
        var done = createCompletedMonthlyTask();
        var old = entityManager.find(Task.class, Long.valueOf(done.id()));
        var course = org.hibernate.Hibernate.unproxy(old.getCourse(), Course.class);
        ReflectionTestUtils.setField(course, "startDate", LocalDate.of(2020, 2, 1));
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2020, 3, 20));
        ReflectionTestUtils.setField(course, "scheduleRevision", 2);
        var cycle = new MonthlyCycle(
                LocalDate.of(2020, 3, 1), LocalDate.of(2020, 3, 20));
        var sibling = persist(new Task(course, old.getTemplate(), 2, cycle, 0,
                new BusinessDayCalculator().calculate(cycle.endDate(), 0, Set.of())));
        entityManager.flush();
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        if (completedSibling) {
            completion.complete(admin, sibling.getId().toString(),
                    new CompleteTaskRequest(sibling.getVersion(), UUID.randomUUID(), "현재 업무 완료"));
        }
        var before = service.detail(admin, sibling.getId().toString()).task();
        var oldSnapshot = new tools.jackson.databind.ObjectMapper().readTree(actions
                .findById(Long.valueOf(done.completionActionLogId())).orElseThrow().getTaskSnapshot());
        entityManager.clear();
        var request = new CancelTaskRequest(done.version(), UUID.randomUUID(), done.completionActionLogId(), null);
        var result = cancellation.cancelCompletion(admin, done.id(), request).task();
        assertEquals("TODO", result.status());
        assertTrue(result.isReadOnly());
        assertEquals(sibling.getId().toString(), result.supersededByTaskId());
        assertEquals(done.periodEnd(), result.periodEnd());
        assertEquals(before, service.detail(admin, sibling.getId().toString()).task());
        assertEquals(oldSnapshot, new tools.jackson.databind.ObjectMapper().readTree(actions
                .findById(Long.valueOf(done.completionActionLogId())).orElseThrow().getTaskSnapshot()));
        assertEquals(2, service.history(admin, done.id(), new TaskActionQuery(0, 20)).totalElements());
        assertEquals(result, cancellation.cancelCompletion(admin, done.id(), request).task());
        var visible = service.list(admin, query("all", 0, 100)).items();
        assertTrue(visible.stream().noneMatch(value -> value.id().equals(done.id())));
        assertTrue(visible.stream().anyMatch(value -> value.id().equals(sibling.getId().toString())));
    }

    // 현재 템플릿의 옛3월 주기를 실제 서비스에서 완료한 상태로 준비
    protected TaskResponse.TaskInfo createCompletedMonthlyTask() {
        var course = entityManager.find(Course.class, normalTasks.getFirst().getCourse().getId());
        var area = entityManager.find(Area.class, ownArea.getId());
        var template = persist(new TaskTemplate(entityManager.find(Business.class, business.getId()), area,
                new CreateTemplateRequest(business.getId().toString(), area.getId().toString(),
                        UUID.randomUUID().toString(), "월 주기 취소", null, ReferenceType.MONTH_END,
                        0, null, null, null, null, null, true, 0, List.of(), List.of())));
        var cycle = new MonthlyCycle(
                LocalDate.of(2020, 3, 1), LocalDate.of(2020, 3, 31));
        var task = persist(new Task(course, template, 3, cycle, 0,
                new BusinessDayCalculator().calculate(cycle.endDate(), 0, Set.of())));
        entityManager.flush();
        return completion.complete(user(role(UserRoleType.ADMIN, null, null, null)), task.getId().toString(),
                new CompleteTaskRequest(task.getVersion(), UUID.randomUUID(), null)).task();
    }

    // 독립적으로 지정한 기대 ID·정렬·전체 건수와 상세 허용 결과를 함께 대조
    protected void assertScope(AuthResponse.UserInfo user, String scope, List<Integer> indexes) {
        var expected = indexes.stream().map(normalTasks::get)
                .sorted(Comparator.comparing(Task::getDueDate, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Task::getId))
                .map(value -> value.getId().toString()).toList();
        var actual = new ArrayList<String>();
        for (int page = 0; page <= expected.size(); page++) {
            var result = service.list(user, query(scope, page, 1));
            assertEquals(expected.size(), result.totalElements(), "전체 건수");
            assertEquals(expected.size(), result.totalPages(), "전체 페이지 수");
            actual.addAll(result.items().stream().map(value -> value.id()).toList());
        }
        assertEquals(expected, actual, "권한·마감 null 마지막·ID 정렬");
        assertEquals(actual.size(), actual.stream().distinct().count(), "공동 담당 중복 없음");
        for (var task : normalTasks) {
            String id = task.getId().toString();
            boolean canRead;
            try {
                assertEquals(id, service.detail(user, id).task().id());
                canRead = true;
            } catch (BusinessException exception) {
                assertEquals(ErrorCode.ACCESS_DENIED, exception.getErrorCode());
                canRead = false;
            }
            if (canRead) {
                assertNotNull(service.history(user, id, new TaskActionQuery(0, 20)));
            } else {
                assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(BusinessException.class,
                        () -> service.history(user, id, new TaskActionQuery(0, 20))).getErrorCode());
            }
            boolean mine = assignedTaskIds.contains(task.getId());
            assertEquals(canRead && (!"mine".equals(scope) || mine), actual.contains(id),
                    "상세 권한과 목록 범위: " + id);
        }
    }

    // 다른 사업의 기존 데이터가 섞이지 않도록 전용 사업 필터 적용
    protected TaskQuery query(String scope, int page, int size) {
        return new TaskQuery(business.getId().toString(), scope, null, null, null, null, null, page, size, null);
    }

    // 실제 저장된 사용자·조직·영역 ID로 인증 응답 구성
    protected AuthResponse.UserInfo user(AuthResponse.RoleInfo... roles) {
        return new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, orgInfo(ownOrg),
                List.of(new AuthResponse.AreaInfo(ownArea.getId().toString(), ownArea.getName())), List.of(roles));
    }

    // 역할별 전체·조직 범위와 리더·열람 유형 구성
    protected AuthResponse.RoleInfo role(
            UserRoleType role, // 실제 조회 역할
            LeaderType leaderType, // 리더만 지정
            ViewerTargetRole viewerTarget, // 열람 전용의 화면 유형
            OrgUnit org // null이면 전체 조직 범위
    ) {
        return new AuthResponse.RoleInfo(role, org == null ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                leaderType, viewerTarget, org == null ? null : orgInfo(org),
                leaderType == LeaderType.AREA
                        ? new AuthResponse.AreaInfo(ownArea.getId().toString(), ownArea.getName()) : null);
    }

    // 저장된 조직을 인증 응답 형식으로 변환
    protected AuthResponse.OrgUnitInfo orgInfo(OrgUnit org) {
        return new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
    }

    // 종료일 경과와 무관한 조회 권한을 검증할 과거 과정 생성
    protected Course course(OrgUnit org, String key) {
        return persist(new Course(business, org,
                new CreateCourseRequest(business.getId().toString(), key, org.getId().toString(), "권한 검증 과정",
                        LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 31), null, List.of())));
    }

    // 서로 다른 영역·일반 및 상시 템플릿으로 중복 없는 업무 생성
    protected Task task(Course course, Area area, String key, ReferenceType type) {
        var template = persist(new TaskTemplate(business, area,
                new CreateTemplateRequest(business.getId().toString(), area.getId().toString(),
                        course.getExternalKey() + "-" + key, key, null, type,
                        type == ReferenceType.ALWAYS ? null : 0, null, null, null, null, null,
                        false, 0, List.of(), List.of())));
        var deadline = type == ReferenceType.ALWAYS ? null
                : new BusinessDayCalculator().calculate(course.getStartDate(), 0, Set.of());
        return persist(new Task(course, template, 0, null, type == ReferenceType.ALWAYS ? null : 0, deadline));
    }

    // SQL 직접 조작 없이 엔티티를 현재 테스트 트랜잭션에 저장
    protected <T> T persist(T entity) {
        entityManager.persist(entity);
        return entity;
    }
}

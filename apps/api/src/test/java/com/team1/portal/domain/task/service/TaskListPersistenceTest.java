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
import com.team1.portal.domain.task.dto.TaskActionResponse;
import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.Clock;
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
class TaskListPersistenceTest {
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private TaskReadService service;
    @Autowired
    private TaskCompletionService completion;
    @Autowired
    private TaskReviewService review;
    @Autowired
    private TaskCancellationService cancellation;
    @Autowired
    private com.team1.portal.domain.task.repository.TaskActionRepository actions;
    @Autowired
    private AuthUserService authUsers;

    @MockitoBean
    private Clock clock;

    private static final Instant FIXED_TIME = Instant.parse("2027-04-01T00:00:00Z");

    private Business business;
    private OrgUnit ownOrg;
    private Area ownArea;
    private User actor;
    private final List<Task> normalTasks = new ArrayList<>();
    private final List<Task> excludedTasks = new ArrayList<>();
    private final Set<Long> assignedTaskIds = new java.util.HashSet<>();

    // T014(원본 보존·이력 조회 부분): 같은 시각의 취소·원본 이력을 ID 역순으로 나누고 다른 업무 이력은 제외
    // 담당자가 완료 → 리더가 완료 취소 → 담당자가 다시 완료 - 기록이 3건 쌓이고 삭제되는 기록 없음
    @Test
    void T014_historyPaginatesCancelledOriginalsAndKeepsActorRole() {
        var task = normalTasks.getFirst();
        var request = new CompleteTaskRequest(0L, UUID.randomUUID(), "완료");
        var first = actions.saveAndFlush(new TaskAction(
                task.getId(), actor.getId(), UserRoleType.ASSIGNEE, request, "{}", FIXED_TIME));
        // 기존 시드와 같은 취소 기록 구조를 만들며 원본 완료 이력은 삭제하지 않음
        var cancelledId = ((Number) entityManager.createNativeQuery("""
                INSERT INTO task_action_logs
                    (task_id, actor_id, actor_role, action, target_action_log_id, memo, created_at)
                VALUES (:taskId, :actorId, 'ADMIN', 'CANCEL_COMPLETION', :targetId, '취소', :createdAt)
                RETURNING id
                """, Long.class)
                .setParameter("taskId", task.getId()).setParameter("actorId", actor.getId())
                .setParameter("targetId", first.getId()).setParameter("createdAt", FIXED_TIME)
                .getSingleResult()).longValue();
        var latest = actions.saveAndFlush(new TaskAction(
                task.getId(), actor.getId(), UserRoleType.LEADER,
                new CompleteTaskRequest(1L, UUID.randomUUID(), null),
                "{}", FIXED_TIME));
        actions.saveAndFlush(new TaskAction(
                normalTasks.get(1).getId(), actor.getId(), UserRoleType.ADMIN,
                new CompleteTaskRequest(0L, UUID.randomUUID(), null),
                "{}", FIXED_TIME));
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var page = service.history(admin, task.getId().toString(),
                new TaskActionQuery(0, 2));
        assertEquals(3, page.totalElements());
        assertEquals(2, page.totalPages());
        assertEquals(List.of(latest.getId().toString(), Long.toString(cancelledId)),
                page.items().stream().map(TaskActionResponse.ActionInfo::id).toList());
        assertEquals(UserRoleType.LEADER, page.items().getFirst().actor().role());
        assertEquals(UserRoleType.ADMIN, page.items().get(1).actor().role());
        assertEquals(first.getId().toString(), page.items().get(1).targetActionLogId());
        assertEquals("취소", page.items().get(1).memo());
        assertNull(page.items().get(1).causedByActionLogId());
        var older = service.history(admin, task.getId().toString(),
                new TaskActionQuery(1, 2));
        assertEquals(first.getId().toString(), older.items().getFirst().id());
        assertEquals(actor.getName(), older.items().getFirst().actor().name());
        assertTrue(service.history(admin, task.getId().toString(),
                new TaskActionQuery(2, 2)).items().isEmpty());
        assertTrue(service.history(admin, normalTasks.get(2).getId().toString(),
                new TaskActionQuery(null, null)).items().isEmpty());
    }

    // 전용 사업의 JPA 데이터만 생성하고 테스트 종료 시 트랜잭션으로 롤백
    @BeforeEach
    void setUp() {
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

    // 완료 이력은 유지하고 확인 상태·처리자·버전을 저장하며 재전송은 이력을 추가하지 않음
    @Test
    void reviewPersistsAlongsideCompletionAndReplaysWithoutDuplicates() {
        var task = entityManager.find(Task.class, normalTasks.getFirst().getId());
        ReflectionTestUtils.setField(task, "requiresReviewSnapshot", true);
        entityManager.flush();
        var assignee = user(role(UserRoleType.ASSIGNEE, null, null, ownOrg));
        var done = completion.complete(assignee, task.getId().toString(),
                new CompleteTaskRequest(task.getVersion(), UUID.randomUUID(), "완료")).task();
        var leader = user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null, ownOrg));
        var request = new ReviewTaskRequest(done.version(), UUID.randomUUID(), " 확인 ");
        var result = review.review(leader, task.getId().toString(), request).task();
        assertEquals("REVIEWED", result.status());
        assertEquals(done.version() + 1, result.version());
        assertEquals(done.completedBy(), result.completedBy());
        assertEquals(done.completionActionLogId(), result.completionActionLogId());
        assertEquals(leader.id(), result.reviewedBy().id());
        assertEquals(FIXED_TIME, result.reviewedAt());
        var saved = actions.findByRequestId(request.requestId()).orElseThrow();
        assertEquals("REVIEW", saved.getAction());
        assertEquals(Long.valueOf(leader.id()), saved.getActorId());
        assertEquals(UserRoleType.LEADER, saved.getActorRole());
        assertNull(saved.getTaskSnapshot());
        assertEquals("확인", saved.getMemo());
        assertEquals(done.version(), saved.getRequestVersion());
        assertEquals(result, review.review(leader, task.getId().toString(), request).task());
        var history = service.history(leader, task.getId().toString(), new TaskActionQuery(0, 20));
        assertEquals(2, history.totalElements());
        assertEquals(List.of("REVIEW", "COMPLETE"), history.items().stream()
                .map(TaskActionResponse.ActionInfo::action).toList());
        entityManager.clear();
        assertEquals("REVIEWED", entityManager.find(Task.class, task.getId()).getStatus());
    }

    // C02(취소·재계산 부분; 원본 날짜 조건은 별도 검증): 관리자 완료 취소는 연결 확인과 원인 ID를 함께 저장하고 새 일정 마감으로 반환
    // C01의 완료 건을 완료 취소 - 리더 확인이 있었다면 함께 해제, 취소 기록 남음, 마감은 새 일정 기준(12/31)으로 다시 표시
    @Test
    void C02_cancellationPreservesOriginalsAndLinksReviewRelease() {
        var done = prepareReviewedTask();
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var task = entityManager.find(Task.class, normalTasks.getFirst().getId());
        var oldSnapshot = actions.findById(Long.valueOf(done.completionActionLogId())).orElseThrow().getTaskSnapshot();
        var course = org.hibernate.Hibernate.unproxy(task.getCourse(), Course.class);
        ReflectionTestUtils.setField(course, "startDate", LocalDate.of(2020, 1, 6));
        ReflectionTestUtils.setField(course, "scheduleRevision", 2);
        entityManager.flush();
        entityManager.clear();
        var changedCourse = entityManager.find(Course.class, course.getId());
        assertEquals(LocalDate.of(2020, 1, 6), changedCourse.getStartDate());
        assertEquals(2, changedCourse.getScheduleRevision());
        var request = new CancelTaskRequest(
                done.version(), UUID.randomUUID(), done.completionActionLogId(), " 완료 취소 ");
        var result = cancellation.cancelCompletion(admin, task.getId().toString(), request).task();
        assertEquals("TODO", result.status());
        assertEquals(done.version() + 1, result.version());
        assertNull(result.completedBy());
        assertNull(result.reviewedBy());
        assertEquals(LocalDate.of(2020, 1, 6), result.rawDueDate());
        var mapper = new tools.jackson.databind.ObjectMapper();
        var preservedSnapshot = actions.findById(Long.valueOf(done.completionActionLogId()))
                .orElseThrow().getTaskSnapshot();
        assertEquals(mapper.readTree(oldSnapshot), mapper.readTree(preservedSnapshot));
        var history = service.history(admin, task.getId().toString(), new TaskActionQuery(0, 20));
        assertEquals(4, history.totalElements());
        var root = history.items().stream().filter(a -> a.action().equals("CANCEL_COMPLETION")).findFirst().orElseThrow();
        var linked = history.items().stream().filter(a -> a.action().equals("CANCEL_REVIEW")).findFirst().orElseThrow();
        assertEquals(root.id(), linked.causedByActionLogId());
        assertEquals(done.reviewActionLogId(), linked.targetActionLogId());
        assertEquals(UserRoleType.ADMIN, linked.actor().role());
        assertEquals(result, cancellation.cancelCompletion(admin, task.getId().toString(), request).task());
        assertEquals(4, service.history(admin, task.getId().toString(), new TaskActionQuery(0, 20)).totalElements());
        entityManager.clear();
        assertEquals("TODO", entityManager.find(Task.class, task.getId()).getStatus());
    }

    // T032: 확인만 취소하면 원래 완료·마감이 유지되며 후속 리더 완료 취소도 가능
    // 관리자가 리더의 확인을 취소 - 성공, 취소 기록 남음, 원래 기록 유지
    @Test
    void T032_cancellingReviewKeepsCompletionAndDeadline() {
        var reviewed = prepareReviewedTask();
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var taskId = reviewed.id();
        var changedCourse = org.hibernate.Hibernate.unproxy(
                entityManager.find(Task.class, Long.valueOf(taskId)).getCourse(), Course.class);
        ReflectionTestUtils.setField(changedCourse, "startDate", LocalDate.of(2020, 1, 6));
        entityManager.flush();
        entityManager.clear();
        assertEquals(LocalDate.of(2020, 1, 6), entityManager.find(Course.class, changedCourse.getId()).getStartDate());
        var result = cancellation.cancelReview(admin, taskId, new CancelTaskRequest(
                reviewed.version(), UUID.randomUUID(), reviewed.reviewActionLogId(), "확인 취소")).task();
        assertEquals("DONE", result.status());
        assertEquals(reviewed.dueDate(), result.dueDate());
        assertEquals(reviewed.completedBy(), result.completedBy());
        assertEquals(reviewed.completionActionLogId(), result.completionActionLogId());
        assertNull(result.reviewedBy());
        var leader = user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null, ownOrg));
        var undone = cancellation.cancelCompletion(leader, taskId,
                new CancelTaskRequest(
                        result.version(), UUID.randomUUID(), result.completionActionLogId(), null)).task();
        assertEquals("TODO", undone.status());
        assertEquals(LocalDate.of(2020, 1, 6), undone.rawDueDate());
    }

    // 완료 원본의 취소 권한만 있어도 연결 확인 권한이 없으면 DB 상태·버전·이력 유지
    @Test
    void leaderCannotCancelReviewedCompletionInDatabase() {
        var reviewed = prepareReviewedTask();
        var leader = user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null, ownOrg));
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(BusinessException.class,
                () -> cancellation.cancelCompletion(leader, reviewed.id(),
                        new CancelTaskRequest(
                                reviewed.version(), UUID.randomUUID(), reviewed.completionActionLogId(), null))).getErrorCode());
        entityManager.clear();
        var unchanged = entityManager.find(Task.class, Long.valueOf(reviewed.id()));
        assertEquals("REVIEWED", unchanged.getStatus());
        assertEquals(reviewed.version(), unchanged.getVersion());
        assertEquals(2, service.history(leader, reviewed.id(), new TaskActionQuery(0, 20)).totalElements());
    }

    // 현재 배정 담당자의 완료와 조직 리더의 확인을 실제 서비스로 준비
    private TaskResponse.TaskInfo prepareReviewedTask() {
        var task = entityManager.find(Task.class, normalTasks.getFirst().getId());
        ReflectionTestUtils.setField(task, "requiresReviewSnapshot", true);
        entityManager.flush();
        var assignee = user(role(UserRoleType.ASSIGNEE, null, null, ownOrg));
        var done = completion.complete(assignee, task.getId().toString(),
                new CompleteTaskRequest(task.getVersion(), UUID.randomUUID(), null)).task();
        return review.review(user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null, ownOrg)),
                task.getId().toString(), new ReviewTaskRequest(done.version(), UUID.randomUUID(), null)).task();
    }

    // 옛 3회차의 실제 기간이 새 2회차로 남으면 같은 업무 ID로 취소하고 번호만 갱신
    @Test
    void cancellationFindsPeriodAfterMonthlyNumberChanges() {
        var done = createCompletedMonthlyTask();
        var old = entityManager.find(Task.class, Long.valueOf(done.id()));
        var course = org.hibernate.Hibernate.unproxy(old.getCourse(), Course.class);
        ReflectionTestUtils.setField(course, "startDate", LocalDate.of(2020, 2, 1));
        ReflectionTestUtils.setField(course, "scheduleRevision", 2);
        entityManager.flush();
        entityManager.clear();
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var result = cancellation.cancelCompletion(admin, done.id(), new CancelTaskRequest(
                done.version(), UUID.randomUUID(), done.completionActionLogId(), null)).task();
        assertEquals(done.id(), result.id());
        assertEquals("TODO", result.status());
        assertEquals(2, result.occurrenceNo());
        assertEquals(LocalDate.of(2020, 3, 1), result.periodStart());
        assertEquals(LocalDate.of(2020, 3, 31), result.periodEnd());
        assertFalse(result.isReadOnly());
        assertNull(result.supersededByTaskId());
    }

    // 새 기간의 미완료 업무가 있으면 부분 유일 제약과 충돌하지 않고 원본을 연결
    @Test
    void cancellationLinksExistingTodoForNewMonthlyPeriod() {
        assertMonthlySiblingPreserved(false);
    }

    // 새 기간의 업무가 이미 완료여도 그 완료·버전·스냅샷까지 취소하지 않음
    @Test
    void cancellationPreservesCompletedTaskForNewMonthlyPeriod() {
        assertMonthlySiblingPreserved(true);
    }

    // 현재 일정의 짧아진 기간에 있는 다른 업무와 옛 완료 업무의 충돌 검증
    private void assertMonthlySiblingPreserved(boolean completedSibling) {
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
    private TaskResponse.TaskInfo createCompletedMonthlyTask() {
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

    // T005(DB 저장 시각 부분): 실제 JPA 저장·수정 시각을 Clock으로 고정하고 생성 시각은 수정 후에도 유지
    // 모든 날짜·시각을 KST로 처리 (서버가 UTC여도 마감일이 하루 밀리지 않음) - 마감일이 기준일 + 오프셋과 일치
    @Test
    void T005_auditingUsesClockForCreationAndUpdate() {
        var task = entityManager.find(Task.class, normalTasks.getFirst().getId());
        // 지연 로딩 프록시가 아닌 실제 엔티티를 변경해야 Hibernate가 수정 사항을 감지
        var course = org.hibernate.Hibernate.unproxy(task.getCourse(), Course.class);
        assertEquals(FIXED_TIME, course.getCreatedAt());
        assertEquals(FIXED_TIME, course.getUpdatedAt());
        assertEquals(FIXED_TIME, task.getCreatedAt());
        assertEquals(FIXED_TIME, task.getUpdatedAt());
        assertEquals(FIXED_TIME, task.getTemplate().getCreatedAt());
        assertEquals(FIXED_TIME, task.getTemplate().getUpdatedAt());
        var assignments = entityManager.createQuery(
                        "select a from CourseAssignee a where a.course.id = :courseId", CourseAssignee.class)
                .setParameter("courseId", course.getId()).getResultList();
        assertEquals(2, assignments.size());
        assertTrue(assignments.stream().allMatch(value -> FIXED_TIME.equals(value.getCreatedAt())));
        var storedUser = entityManager.find(User.class, actor.getId());
        var storedRole = persist(new UserRole(storedUser, UserRoleType.LEADER,
                RoleScopeType.ORG_UNIT, entityManager.find(OrgUnit.class, ownOrg.getId()),
                LeaderType.AREA, null, entityManager.find(Area.class, ownArea.getId())));
        entityManager.flush();
        assertEquals(FIXED_TIME, storedUser.getCreatedAt());
        assertEquals(FIXED_TIME, storedUser.getUpdatedAt());
        assertEquals(FIXED_TIME, storedRole.getCreatedAt());
        Instant changedAt = FIXED_TIME.plusSeconds(60);
        when(clock.instant()).thenReturn(changedAt);
        ReflectionTestUtils.setField(course, "capacity", 12);
        storedUser.applySeedData("이름 변경", UserStatus.ACTIVE, storedUser.getOrgUnit());
        entityManager.flush();
        entityManager.clear();
        var reloaded = entityManager.find(Course.class, course.getId());
        assertEquals(FIXED_TIME, reloaded.getCreatedAt());
        assertEquals(12, reloaded.getCapacity());
        assertEquals(changedAt, reloaded.getUpdatedAt());
        var reloadedUser = entityManager.find(User.class, actor.getId());
        assertEquals(FIXED_TIME, reloadedUser.getCreatedAt());
        assertEquals(changedAt, reloadedUser.getUpdatedAt());
        assertEquals(FIXED_TIME, entityManager.find(UserRole.class, storedRole.getId()).getCreatedAt());
    }

    // P01(조회 부분)·T037·T051·T056(조회 부분): 역할별 all 목록과 상세 권한을 비교하고 작은 페이지로 실제 count 쿼리 실행
    // 조직 단위 1 리더가 조직 단위 2 과정의 요약, 할 일, 확인 API 호출 - 거부 (전체 공개 조직 단위가 아니면)
    // 담당자가 폐쇄 조직 과정 조회 - 보이지 않음
    // 같은 사람이 조직 2의 영역 1 할 일 조회 - 거부
    // 영역 2 리더(조직 단위 리더 아님)가 자기 조직의 영역 1 할 일 조회 - 성공 (보기만, 확인 버튼 없음)
    @Test
    void P01_T037_T051_T056_roleScopesMatchDetailAndPageCounts() {
        var assignee = user(role(UserRoleType.ASSIGNEE, null, null, ownOrg));
        var orgLeader = role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null, ownOrg);
        var areaLeader = role(UserRoleType.LEADER, LeaderType.AREA, null, ownOrg);
        assertScope(assignee, "all", List.of(0, 2));
        assertScope(user(orgLeader), "all", List.of(0, 1, 2, 6, 7, 8));
        assertScope(user(areaLeader), "all", List.of(0, 1, 2, 3, 5, 6, 7, 8));
        assertScope(user(orgLeader, areaLeader), "all", List.of(0, 1, 2, 3, 5, 6, 7, 8));
        assertScope(user(role(UserRoleType.ADMIN, null, null, null)), "all",
                List.of(0, 1, 2, 3, 4, 5, 6, 7, 8));
        assertScope(user(role(UserRoleType.VIEWER, null, ViewerTargetRole.ASSIGNEE, ownOrg)),
                "all", List.of(0, 2));
        assertScope(user(role(UserRoleType.VIEWER, null, ViewerTargetRole.LEADER, ownOrg)),
                "all", List.of(0, 1, 2));
        assertScope(user(role(UserRoleType.VIEWER, null, ViewerTargetRole.ADMIN, null)),
                "all", List.of(0, 1, 2, 3, 4, 5));
    }

    // mine은 실제 배정과 조회 권한의 교집합이며 공동 담당이 목록·건수를 중복시키지 않음
    @Test
    void mineIntersectsAssignmentsWithoutDuplicateRows() {
        assertScope(user(role(UserRoleType.ASSIGNEE, null, null, ownOrg)), "mine", List.of(0, 2));
        assertScope(user(role(UserRoleType.LEADER, LeaderType.AREA, null, ownOrg)),
                "mine", List.of(0, 2, 6, 8));
        assertScope(user(role(UserRoleType.ADMIN, null, null, null)), "mine", List.of(0, 2, 6, 8));
    }

    // 담당 영역이 늘어나도 리더 지정 영역 밖의 타 조직 업무는 목록·상세 모두 차단
    @Test
    void additionalUserAreasDoNotExpandLeaderScope() {
        var otherArea = normalTasks.get(1).getArea();
        var managedActor = entityManager.find(User.class, actor.getId());
        var managedOrg = entityManager.find(OrgUnit.class, ownOrg.getId());
        var managedArea = entityManager.find(Area.class, ownArea.getId());
        persist(new UserArea(managedActor, entityManager.find(Area.class, otherArea.getId())));
        persist(new UserRole(managedActor, UserRoleType.ASSIGNEE,
                RoleScopeType.ORG_UNIT, managedOrg, null, null));
        persist(new UserRole(managedActor, UserRoleType.LEADER,
                RoleScopeType.ORG_UNIT, managedOrg, LeaderType.AREA, null, managedArea));
        entityManager.flush();
        entityManager.clear();
        var expanded = authUsers.currentUser(actor.getId()).user();
        assertEquals(List.of(otherArea.getId().toString()),
                expanded.areas().stream().map(AuthResponse.AreaInfo::id).toList());
        assertEquals(ownArea.getId().toString(), expanded.roles().stream()
                .filter(value -> value.leaderType() == LeaderType.AREA).findFirst().orElseThrow().area().id());
        assertScope(expanded, "all", List.of(0, 1, 2, 3, 5, 6, 7, 8));
    }

    // Y 담당자는 같은 담당 과정의 N 영역을 조회하고 담당하지 않은 같은 조직 과정은 제외
    @Test
    void crossAreaSettingBelongsToViewingAssignee() {
        var actorEntity = entityManager.find(User.class, actor.getId());
        var ownOrgEntity = entityManager.find(OrgUnit.class, ownOrg.getId());
        var ownAreaEntity = entityManager.find(Area.class, ownArea.getId());
        ownAreaEntity.applySeedData(ownAreaEntity.getName(), 0, true, true);
        var targetArea = entityManager.find(Area.class, normalTasks.get(1).getArea().getId());
        targetArea.applySeedData(targetArea.getName(), 1, true, false);
        persist(new UserArea(actorEntity, ownAreaEntity));
        persist(new UserRole(actorEntity, UserRoleType.ASSIGNEE,
                RoleScopeType.ORG_UNIT, ownOrgEntity, null, null));
        var unassignedCourse = course(ownOrgEntity, UUID.randomUUID().toString());
        normalTasks.add(task(unassignedCourse, targetArea, "미배정 과정", ReferenceType.COURSE_START));
        entityManager.flush();
        entityManager.clear();
        var assignee = authUsers.currentUser(actor.getId()).user();
        assertTrue(assignee.areas().getFirst().allowCrossAreaView());
        assertScope(assignee, "all", List.of(0, 1, 2));
        assertScope(assignee, "mine", List.of(0, 2));
    }

    // 소속 영역 개수가 비정상이어도 목록·상세에서 배정 영역만 허용
    @Test
    void invalidAreaCountRestrictsBothListAndDetail() {
        var original = user(role(UserRoleType.ASSIGNEE, null, null, ownOrg));
        for (List<AuthResponse.AreaInfo> areas : List.of(
                List.<AuthResponse.AreaInfo>of(),
                List.of(new AuthResponse.AreaInfo(ownArea.getId().toString(), "허용 영역", true),
                        new AuthResponse.AreaInfo("999999", "다른 영역", false)))) {
            var current = new AuthResponse.UserInfo(original.id(), original.email(), original.name(),
                    original.status(), original.orgUnit(), areas, original.roles());
            assertScope(current, "all", List.of(0, 2));
            assertScope(current, "mine", List.of(0, 2));
        }
    }

    // 보관·대체 업무는 관리자 상세에서 허용해도 기본 목록에서는 제외
    @Test
    void listExclusionsRemainSeparateFromDetailAuthorization() {
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var page = service.list(admin, query("all", 0, 100));
        assertEquals(9, page.totalElements());
        for (var task : excludedTasks) {
            String id = task.getId().toString();
            assertEquals(id, service.detail(admin, id).task().id());
            assertTrue(page.items().stream().noneMatch(value -> value.id().equals(id)));
        }
    }

    // 독립적으로 지정한 기대 ID·정렬·전체 건수와 상세 허용 결과를 함께 대조
    private void assertScope(AuthResponse.UserInfo user, String scope, List<Integer> indexes) {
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
    private TaskQuery query(String scope, int page, int size) {
        return new TaskQuery(business.getId().toString(), scope, null, null, null, null, null, page, size);
    }

    // 실제 저장된 사용자·조직·영역 ID로 인증 응답 구성
    private AuthResponse.UserInfo user(AuthResponse.RoleInfo... roles) {
        return new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, orgInfo(ownOrg),
                List.of(new AuthResponse.AreaInfo(ownArea.getId().toString(), ownArea.getName())), List.of(roles));
    }

    // 역할별 전체·조직 범위와 리더·열람 유형 구성
    private AuthResponse.RoleInfo role(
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
    private AuthResponse.OrgUnitInfo orgInfo(OrgUnit org) {
        return new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
    }

    // 종료일 경과와 무관한 조회 권한을 검증할 과거 과정 생성
    private Course course(OrgUnit org, String key) {
        return persist(new Course(business, org,
                new CreateCourseRequest(business.getId().toString(), key, org.getId().toString(), "권한 검증 과정",
                        LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 31), null, List.of())));
    }

    // 서로 다른 영역·일반 및 상시 템플릿으로 중복 없는 업무 생성
    private Task task(Course course, Area area, String key, ReferenceType type) {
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
    private <T> T persist(T entity) {
        entityManager.persist(entity);
        return entity;
    }
}

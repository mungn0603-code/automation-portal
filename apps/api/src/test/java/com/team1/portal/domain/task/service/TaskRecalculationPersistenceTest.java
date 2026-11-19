package com.team1.portal.domain.task.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CreateTaskMemoRequest;
import com.team1.portal.domain.task.dto.ResolveTaskIssueRequest;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.task.entity.TaskMemo;
import com.team1.portal.domain.task.repository.TaskIssueRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class TaskRecalculationPersistenceTest {

    @Autowired
    private EntityManager em;

    @Autowired
    private TaskGenerationService generation;

    @Autowired
    private TaskRecalculationService service;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private TaskIssueRepository issues;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private ObjectMapper mapper;

    private Business business;
    @Autowired
    private TaskIssueResolutionService resolution;

    private Area area;
    private Course course;
    private List<Task> original;

    // 독립된 사업·과정·템플릿만 생성하고 모든 데이터는 시험 트랜잭션에서 롤백
    @BeforeEach
    void setUp() {
        String key = UUID.randomUUID().toString();
        business = new Business("재계산 " + key, 0, true);
        area = new Area("recalc-" + key, "재계산 영역 " + key, 0, true, false);
        var org = new OrgUnit("재계산 조직 " + key, 0, true, false);
        em.persist(business);
        em.persist(area);
        em.persist(org);
        em.flush();
        em.persist(template("MONTH", ReferenceType.MONTH_END));
        course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), "recalc-" + key,
                org.getId().toString(), "재계산 과정", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31),
                null, List.of()));
        em.persist(course);
        em.flush();
        generation.generate(course);
        original = tasks.findAllLockedByCourseId(course.getId());
    }

    // 월 주기 연장은 기존 ID·실제 기간을 유지하며 새 주기만 DB에 저장
    @Test
    void persistsExtendedScheduleAndNewPeriod() {
        var ids = original.stream().map(Task::getId).toList();
        course.changeSchedule(course.getStartDate(), LocalDate.of(2027, 4, 30));
        var result = service.recalculateSchedule(course.getId());
        em.clear();
        var saved = tasks.findAllLockedByCourseId(course.getId());

        assertEquals(4, saved.size());
        assertEquals(ids, saved.subList(0, 3).stream().map(Task::getId).toList());
        assertEquals(1, result.createdTaskCount());
        assertEquals(0, result.updatedTaskCount());
        assertEquals(0, result.deadlineChangedTaskCount());
        assertEquals(2, saved.getFirst().getScheduleRevision());
        assertEquals(LocalDate.of(2027, 4, 1), saved.getLast().getPeriodStart());
        assertEquals(2, em.find(Course.class, course.getId()).getScheduleRevision());
    }

    // 사라진 월 주기는 삭제하지 않고 대체 상태로 보존하며 새 기간만 현재 목록에 남김
    @Test
    void retainsSupersededRowsAndCreatesNewPeriods() {
        var oldIds = original.stream().map(Task::getId).toList();
        course.changeSchedule(LocalDate.of(2027, 1, 15), course.getEndDate());
        var result = service.recalculateSchedule(course.getId());
        em.clear();

        assertEquals(3, result.supersededTaskCount());
        assertEquals(3, result.createdTaskCount());
        assertTrue(oldIds.stream().allMatch(id -> em.find(Task.class, id).isSuperseded()));
        var saved = tasks.findAllLockedByCourseId(course.getId());
        assertEquals(3, saved.size());
        assertTrue(saved.stream().noneMatch(task -> oldIds.contains(task.getId())));
        assertEquals(LocalDate.of(2027, 1, 15), saved.getFirst().getPeriodStart());
    }

    // 완료된 같은 기간은 번호·버전·마감을 유지하고 새 번호에 중복 생성하지 않음
    @Test
    void preservesCompletedPeriodAndVersionWhenOccurrenceNumberShifts() {
        var completed = original.get(1);
        completed.complete();
        em.flush();
        long version = completed.getVersion();
        var deadline = completed.getDeadlineAdjustment();
        course.changeSchedule(LocalDate.of(2027, 2, 1), course.getEndDate());
        var result = service.recalculateSchedule(course.getId());
        em.clear();
        var saved = em.find(Task.class, completed.getId());

        assertEquals(1, result.preservedCompletedTaskCount());
        assertEquals(0, result.createdTaskCount());
        assertEquals(0, result.mismatchCount());
        assertEquals("DONE", saved.getStatus());
        assertEquals(2, saved.getOccurrenceNo());
        assertEquals(version, saved.getVersion());
        assertEquals(deadline, saved.getDeadlineAdjustment());
    }

    // 새 주기와 겹치는 완료 기록은 그대로 두고 불일치를 한 번만 저장
    @Test
    void persistsMismatchWithoutOverwritingCompletionOrDuplicatingIssue() {
        var completed = original.getFirst();
        completed.complete();
        completed.review();
        em.flush();
        long version = completed.getVersion();
        var deadline = completed.getDeadlineAdjustment();
        course.changeSchedule(LocalDate.of(2027, 1, 15), course.getEndDate());
        var first = service.recalculateSchedule(course.getId());
        var second = service.recalculateSchedule(course.getId());
        em.clear();
        var saved = em.find(Task.class, completed.getId());
        var storedIssues = issues.findAllByTask_Course_IdAndIssueTypeAndDetectedScheduleRevision(
                course.getId(), TaskIssue.Type.SCHEDULE_MISMATCH, 2);

        assertEquals(1, first.mismatchCount());
        assertEquals(0, second.mismatchCount());
        assertEquals(0, second.createdTaskCount());
        assertEquals(1, storedIssues.size());
        assertEquals("REVIEWED", saved.getStatus());
        assertEquals(version, saved.getVersion());
        assertEquals(deadline, saved.getDeadlineAdjustment());
        var details = mapper.readTree(storedIssues.getFirst().getDetails());
        assertEquals("2027-01-01", details.get("before").get("periodStart").asString());
        assertEquals("2027-01-15", details.get("expected").get(0).get("periodStart").asString());
        assertNull(storedIssues.getFirst().getResolvedAt());
        var actor = new User(UUID.randomUUID() + "@example.com", "해결 관리자", UserStatus.ACTIVE, null);
        em.persist(actor);
        em.flush();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var issueId = storedIssues.getFirst().getId();
        resolution.resolve(admin, issueId.toString(), new ResolveTaskIssueRequest("검토 완료"));
        assertEquals(0, service.recalculateSchedule(course.getId()).mismatchCount());
        var currentCourse = em.find(Course.class, course.getId());
        currentCourse.changeSchedule(LocalDate.of(2027, 1, 20), currentCourse.getEndDate());
        assertEquals(1, service.recalculateSchedule(course.getId()).mismatchCount());
        em.clear();
        assertNotNull(em.find(TaskIssue.class, issueId).getResolvedAt());
        assertEquals(details, mapper.readTree(em.find(TaskIssue.class, issueId).getDetails()));
        var newIssues = issues.findAllByTask_Course_IdAndIssueTypeAndDetectedScheduleRevision(
                course.getId(), TaskIssue.Type.SCHEDULE_MISMATCH, 3);
        assertEquals(1, newIssues.size());
        assertNull(newIssues.getFirst().getResolvedAt());
        assertEquals(version, em.find(Task.class, completed.getId()).getVersion());
    }

    // 상시 업무의 버전·원래 메모는 재계산 뒤에도 그대로 유지
    @Test
    void keepsAlwaysTaskAndMemoUntouched() {
        var alwaysTemplate = template("ALWAYS", ReferenceType.ALWAYS);
        em.persist(alwaysTemplate);
        var always = new Task(course, alwaysTemplate, 0, null, null, null);
        em.persist(always);
        var actor = new User(UUID.randomUUID() + "@example.com", "시험 관리자", UserStatus.ACTIVE, null);
        em.persist(actor);
        em.flush();
        var memo = new TaskMemo(always.getId(), actor, UserRoleType.ADMIN,
                new CreateTaskMemoRequest(UUID.randomUUID(), "유지할 상시 메모"), Instant.parse("2026-11-10T01:00:00Z"));
        em.persist(memo);
        em.flush();
        long version = always.getVersion();
        course.changeSchedule(course.getStartDate(), LocalDate.of(2027, 4, 30));
        service.recalculateSchedule(course.getId());
        em.clear();

        assertEquals(version, em.find(Task.class, always.getId()).getVersion());
        assertFalse(em.find(Task.class, always.getId()).isSuperseded());
        assertEquals("유지할 상시 메모", em.find(TaskMemo.class, memo.getId()).getContent());
        assertEquals(always.getId(), em.find(TaskMemo.class, memo.getId()).getTaskId());
    }

    // 같은 일정 재실행은 불필요한 UPDATE와 업무 version 증가를 만들지 않음
    @Test
    void identicalRecalculationDoesNotIncrementTaskVersions() {
        var ids = original.stream().map(Task::getId).toList();
        var versions = original.stream().map(Task::getVersion).toList();
        var result = service.recalculateSchedule(course.getId());
        em.clear();
        assertEquals(0, result.updatedTaskCount());
        assertEquals(0, result.createdTaskCount());
        assertEquals(versions, ids.stream().map(id -> em.find(Task.class, id).getVersion()).toList());
    }

    // 독립 호출로 일부 재계산만 커밋하지 못하도록 기존 변경 트랜잭션을 필수로 요구
    @Test
    void requiresExistingTransaction() {
        var outside = new TransactionTemplate(transactions);
        outside.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        outside.executeWithoutResult(status -> assertThrows(IllegalTransactionStateException.class,
                () -> service.recalculateSchedule(course.getId())));
    }

    // 현재 사업의 유형별 템플릿을 준비
    private TaskTemplate template(String key, ReferenceType type) {
        return new TaskTemplate(business, area, new CreateTemplateRequest(business.getId().toString(),
                area.getId().toString(), key, "재계산 업무", "운영", type,
                type == ReferenceType.ALWAYS ? null : 0, null, null, null, null, null,
                type != ReferenceType.ALWAYS, 0, List.of(), List.of()));
    }
}

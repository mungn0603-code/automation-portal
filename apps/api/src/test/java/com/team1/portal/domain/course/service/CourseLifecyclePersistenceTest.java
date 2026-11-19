package com.team1.portal.domain.course.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.MonthlyCycleCalculator;
import com.team1.portal.domain.course.dto.*;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.*;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.*;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CourseLifecyclePersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private CourseLifecycleService service;

    @Autowired
    private CourseRepository courses;

    @Autowired
    private CourseService reads;

    @Autowired
    private CourseHistoryService history;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private TaskGenerationService generation;

    @Autowired
    private TaskCompletionService completion;

    @Autowired
    private TaskCancellationService cancellation;

    @Autowired
    private TaskReviewService review;

    @Autowired
    private TaskMemoService memos;

    @Autowired
    private TaskReadService taskReads;

    @Autowired
    private Clock clock;

    @Autowired
    private CourseRestoreService restoration;

    @Autowired
    private com.team1.portal.domain.template.service.TaskTemplateService templates;

    @Autowired
    private tools.jackson.databind.ObjectMapper mapper;

    private Course course;
    private User actor;
    private Business business;
    private AuthResponse.UserInfo admin;
    private Task regular;
    private Task always;
    private long documentId;
    private long tagId;

    // 삭제할 연결과 보존할 문서·태그 원본, 일반·상시 업무를 독립된 과정에 준비한다.
    @BeforeEach
    void setUp() {
        String key = UUID.randomUUID().toString();
        business = new Business("삭제 사업 " + key, 0, true);
        var org = new OrgUnit("삭제 조직 " + key, 0, true, false);
        var area = new Area(key, "삭제 영역 " + key, 0, true, false);
        actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, org);
        for (var entity : List.of(business, org, area, actor)) {
            em.persist(entity);
        }
        em.persist(new UserRole(actor, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        var normal = new TaskTemplate(business, area, new CreateTemplateRequest(business.getId().toString(),
                area.getId().toString(), "END", "일반 업무", "운영", ReferenceType.COURSE_END,
                0, null, null, null, null, null, false, 0, List.of(), List.of()));
        var permanent = new TaskTemplate(business, area, new CreateTemplateRequest(business.getId().toString(),
                area.getId().toString(), "ALWAYS", "상시 업무", "운영", ReferenceType.ALWAYS,
                null, null, null, null, null, null, false, 1, List.of(), List.of()));
        em.persist(normal);
        em.persist(permanent);
        LocalDate today = LocalDate.now(clock);
        course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), key,
                org.getId().toString(), "삭제 대상", today, today.plusDays(30), 30, List.of()));
        em.persist(course);
        em.persist(new CourseAssignee(course, area, actor));
        em.flush();
        generation.generate(course);
        var generated = tasks.findAllLockedByCourseId(course.getId());
        regular = generated.stream().filter(t -> t.getReferenceTypeSnapshot() == ReferenceType.COURSE_END)
                .findFirst().orElseThrow();
        always = generated.stream().filter(t -> t.getReferenceTypeSnapshot() == ReferenceType.ALWAYS)
                .findFirst().orElseThrow();
        long type = jdbc.queryForObject("INSERT INTO document_types (name) VALUES (?) RETURNING id", Long.class, key);
        documentId = jdbc.queryForObject("""
                INSERT INTO documents (document_type_id, title, business_scope, source_type, external_url,
                    index_status, created_by, created_at, updated_at)
                VALUES (?, ?, 'ALL', 'LINK', 'https://example.com', 'READY', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                RETURNING id
                """, Long.class, type, key, actor.getId());
        tagId = jdbc.queryForObject("INSERT INTO tags (business_id, name) VALUES (?, ?) RETURNING id",
                Long.class, business.getId(), key);
        jdbc.update("INSERT INTO task_documents (task_id, document_id) VALUES (?, ?)", regular.getId(), documentId);
        jdbc.update("INSERT INTO task_tags (task_id, tag_id, tag_name) VALUES (?, ?, ?)", regular.getId(), tagId, key);
        admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(), UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }

    // 이력 없는 과정은 업무·연결·배정을 삭제하고 공유 문서·태그와 별도 감사는 보존한다.
    @Test
    void deletesUnprocessedCourseAndKeepsSharedSources() {
        long courseId = course.getId();
        String externalKey = course.getExternalKey();
        var result = service.delete(admin, String.valueOf(courseId), 0L);
        em.clear();
        assertEquals(CourseDeletionResponse.Disposition.DELETED, result.disposition());
        assertFalse(courses.existsById(courseId));
        assertFalse(courses.existsByExternalKey(externalKey));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM tasks WHERE course_id = ?", Long.class, courseId));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM course_assignees WHERE course_id = ?", Long.class, courseId));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM task_documents WHERE task_id = ?", Long.class, regular.getId()));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM task_tags WHERE task_id = ?", Long.class, regular.getId()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM documents WHERE id = ?", Long.class, documentId));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM tags WHERE id = ?", Long.class, tagId));
        assertAudit(courseId, "COURSE_DELETE");
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.delete(admin, String.valueOf(courseId), 0L)).getErrorCode());
    }

    // 완료 취소·대체 업무·상시 메모도 이력으로 보며 보관은 상태·스냅샷·배정을 변경하지 않는다.
    @ParameterizedTest
    @ValueSource(strings = {"COMPLETE", "REVIEWED", "CANCELLED", "SUPERSEDED", "MEMO"})
    void archivesEveryProcessingHistoryWithoutDeletingSnapshots(String kind) {
        if (kind.equals("MEMO")) {
            memos.add(admin, always.getId().toString(), new CreateTaskMemoRequest(UUID.randomUUID(), "확인 기록"));
        } else {
            if (kind.equals("REVIEWED")) {
                templates.update(admin, regular.getTemplate().getId().toString(), mapper.readValue(
                        "{\"version\":" + regular.getTemplate().getVersion() + ",\"requiresReview\":true}",
                        com.team1.portal.domain.template.dto.UpdateTemplateRequest.class));
            }
            var done = completion.complete(admin, regular.getId().toString(),
                    new CompleteTaskRequest(regular.getVersion(), UUID.randomUUID(), "완료 기록"));
            if (kind.equals("REVIEWED")) {
                review.review(admin, regular.getId().toString(),
                        new ReviewTaskRequest(done.task().version(), UUID.randomUUID(), "확인 기록"));
            } else if (!kind.equals("COMPLETE")) {
                cancellation.cancelCompletion(admin, regular.getId().toString(), new CancelTaskRequest(
                        done.task().version(), UUID.randomUUID(), done.task().completionActionLogId(), "취소"));
                if (kind.equals("SUPERSEDED")) {
                    regular.supersede();
                }
            }
        }
        em.flush();
        em.clear();
        course = em.find(Course.class, course.getId());
        regular = em.find(Task.class, regular.getId());
        always = em.find(Task.class, always.getId());
        var documentSnapshot = List.copyOf(regular.getDocumentIds());
        var tagSnapshot = java.util.Map.copyOf(regular.getTagNamesSnapshot());
        long taskVersion = regular.getVersion();
        String status = regular.getStatus();
        long actionCount = jdbc.queryForObject("SELECT count(*) FROM task_action_logs WHERE task_id = ?",
                Long.class, regular.getId());
        var result = service.delete(admin, course.getId().toString(), course.getVersion());
        em.clear();
        var stored = em.find(Course.class, course.getId());
        var storedTask = em.find(Task.class, regular.getId());
        assertEquals(CourseDeletionResponse.Disposition.ARCHIVED, result.disposition());
        assertNotNull(stored.getDeletedAt());
        assertEquals(1, stored.getVersion());
        assertEquals(status, storedTask.getStatus());
        assertEquals(taskVersion, storedTask.getVersion());
        assertEquals(documentSnapshot, List.copyOf(storedTask.getDocumentIds()));
        assertEquals(tagSnapshot, storedTask.getTagNamesSnapshot());
        assertEquals(actionCount, jdbc.queryForObject("SELECT count(*) FROM task_action_logs WHERE task_id = ?",
                Long.class, regular.getId()));
        assertEquals(kind.equals("MEMO") ? 1 : 0, jdbc.queryForObject(
                "SELECT count(*) FROM task_memos WHERE task_id = ?", Long.class, always.getId()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM course_assignees WHERE course_id = ?",
                Long.class, course.getId()));
        assertTrue(courses.existsByExternalKey(course.getExternalKey()));
        assertEquals(0, reads.list(admin, business.getId().toString(), 0, 20,
                new CourseListFilter(null, null, null, null, null, null)).totalElements());
        var archivedFilter = new CourseListFilter(course.getExternalKey(), course.getOrgUnit().getId().toString(),
                null, null, null, null);
        var archivedPage = reads.list(admin, business.getId().toString(), 0, 1, archivedFilter, "archived");
        assertEquals(1, archivedPage.totalElements());
        assertEquals(1, archivedPage.totalPages());
        assertEquals(course.getId().toString(), archivedPage.items().getFirst().id());
        assertEquals(stored.getDeletedAt(), archivedPage.items().getFirst().archivedAt());
        assertTrue(archivedPage.items().getFirst().isReadOnly());
        var outside = reads.list(admin, business.getId().toString(), 1, 1, archivedFilter, "archived");
        assertTrue(outside.items().isEmpty());
        assertEquals(1, outside.totalElements());
        assertEquals(0, reads.list(admin, business.getId().toString(), 0, 20,
                new CourseListFilter("존재하지 않는 과정", null, null, null, null, null), "archived").totalElements());
        assertEquals(stored.getDeletedAt(), reads.detail(admin, course.getId().toString()).course().archivedAt());
        var changes = history.changes(admin, course.getId().toString(), 0, 20);
        assertEquals(1, changes.totalElements());
        assertEquals("COURSE_ARCHIVE", changes.items().getFirst().source().name());
        assertEquals("archivedAt", changes.items().getFirst().changes().getFirst().field());
        assertTrue(taskReads.detail(admin, regular.getId().toString()).task().isReadOnly());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.delete(admin, course.getId().toString(), stored.getVersion())).getErrorCode());
        assertAudit(course.getId(), "COURSE_ARCHIVE");
    }

    // 보관 중 바뀐 내용·기준 종류·휴일을 복원 시 반영하고 완료·메모·배정은 유지한다.
    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void restoresLatestRulesWithoutReplacingCompletedWorkOrMemos(
            boolean retireAlways, // 보관 중 상시 템플릿을 비활성화했는지
            boolean transition // 보관 중 일반·상시 기준 종류까지 바꿨는지
    ) {
        em.clear();
        course = em.find(Course.class, course.getId());
        regular = em.find(Task.class, regular.getId());
        always = em.find(Task.class, always.getId());
        var completed = completion.complete(admin, regular.getId().toString(),
                new CompleteTaskRequest(regular.getVersion(), UUID.randomUUID(), "복원 전 완료"));
        memos.add(admin, always.getId().toString(), new CreateTaskMemoRequest(UUID.randomUUID(), "보존 메모"));
        service.delete(admin, course.getId().toString(), course.getVersion());
        long archivedVersion = course.getVersion();
        long scheduleRevision = course.getScheduleRevision();
        var completedTitle = regular.getTitleSnapshot();
        long completedVersion = regular.getVersion();
        String regularTransition = transition ? ",\"referenceType\":\"MONTH_END\"" : "";
        String alwaysTransition = transition ? ",\"referenceType\":\"COURSE_START\",\"defaultOffsetDays\":0" : "";
        templates.update(admin, regular.getTemplate().getId().toString(), mapper.readValue(
                "{\"version\":" + regular.getTemplate().getVersion()
                        + ",\"title\":\"변경된 완료 규칙\",\"defaultOffsetDays\":-3" + regularTransition + "}",
                com.team1.portal.domain.template.dto.UpdateTemplateRequest.class));
        templates.update(admin, always.getTemplate().getId().toString(), mapper.readValue(
                "{\"version\":" + always.getTemplate().getVersion()
                        + ",\"title\":\"변경된 상시 규칙\",\"isActive\":" + !retireAlways + alwaysTransition + "}",
                com.team1.portal.domain.template.dto.UpdateTemplateRequest.class));
        var area = regular.getArea();
        var added = templates.create(admin, new CreateTemplateRequest(business.getId().toString(),
                area.getId().toString(), "RESTORE-NEW", "복원 후 신규 업무", "운영", ReferenceType.COURSE_END,
                -2, null, null, null, null, null, false, 2, List.of(), List.of()));
        LocalDate rawDueDate = course.getEndDate().minusDays(2);
        jdbc.update("""
                INSERT INTO holidays (holiday_date, name, source) VALUES (?, '복원 검증 휴일', 'MANUAL')
                ON CONFLICT (holiday_date, source) DO NOTHING
                """, rawDueDate);
        em.flush();
        var result = restoration.restore(admin, course.getId().toString(), new RestoreCourseRequest(archivedVersion));
        em.clear();
        var stored = em.find(Course.class, course.getId());
        assertNull(stored.getDeletedAt());
        assertEquals(archivedVersion + 1, result.course().version());
        assertEquals(scheduleRevision, stored.getScheduleRevision());
        int monthlyCount = new MonthlyCycleCalculator().calculate(stored.getStartDate(), stored.getEndDate()).size();
        assertEquals(1 + (transition ? monthlyCount + (retireAlways ? 0 : 1) : 0),
                result.recalculation().createdTaskCount());
        assertEquals(1, result.recalculation().preservedCompletedTaskCount());
        var storedDone = em.find(Task.class, regular.getId());
        assertEquals("DONE", storedDone.getStatus());
        assertEquals(ReferenceType.COURSE_END, storedDone.getReferenceTypeSnapshot());
        assertEquals(completedTitle, storedDone.getTitleSnapshot());
        assertEquals(completedVersion, storedDone.getVersion());
        assertEquals(completed.task().completionActionLogId(),
                taskReads.detail(admin, regular.getId().toString()).task().completionActionLogId());
        var storedAlways = em.find(Task.class, always.getId());
        assertEquals(ReferenceType.ALWAYS, storedAlways.getReferenceTypeSnapshot());
        assertEquals(retireAlways || transition, storedAlways.isSuperseded());
        assertEquals(retireAlways || transition ? "상시 업무" : "변경된 상시 규칙", storedAlways.getTitleSnapshot());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM task_memos WHERE task_id = ?", Long.class, always.getId()));
        var created = tasks.findAllLockedByCourseId(stored.getId()).stream()
                .filter(task -> task.getTemplate().getId().toString().equals(added.template().id())).findFirst().orElseThrow();
        assertEquals(rawDueDate, created.getRawDueDate());
        assertTrue(created.getDueDate().isBefore(rawDueDate));
        assertEquals(1, reads.list(admin, business.getId().toString(), 0, 20,
                new CourseListFilter(null, null, null, null, null, null)).totalElements());
        assertEquals(1, result.course().assignees().size());
        var changes = history.changes(admin, course.getId().toString(), 0, 20);
        assertEquals("COURSE_RESTORE", changes.items().getFirst().source().name());
        assertNull(changes.items().getFirst().changes().getFirst().after());
        assertAudit(course.getId(), "COURSE_RESTORE");
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> restoration.restore(admin, course.getId().toString(), new RestoreCourseRequest(stored.getVersion())))
                .getErrorCode());
    }

    // 과정이 사라져도 외래 키 없는 감사 대상 ID와 실제 관리자·처리 결과를 유지한다.
    private void assertAudit(long courseId, String action) {
        var saved = em.createQuery("""
                select a from AuditLog a where a.targetType = 'COURSE' and a.targetId = :id and a.action = :action
                """, AuditLog.class).setParameter("id", courseId).setParameter("action", action).getResultList();
        assertEquals(1, saved.size());
        assertEquals(actor.getId(), saved.getFirst().getActor().getId());
        if (action.equals("COURSE_RESTORE")) {
            assertTrue(saved.getFirst().getBeforeData().contains("archivedAt"));
        } else {
            assertTrue(saved.getFirst().getBeforeData().contains(course.getExternalKey()));
        }
        assertTrue(saved.getFirst().getAfterData().contains("ADMIN"));
    }
}

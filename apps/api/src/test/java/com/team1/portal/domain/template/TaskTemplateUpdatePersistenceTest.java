package com.team1.portal.domain.template;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CreateTaskMemoRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskMemo;
import com.team1.portal.domain.task.service.TaskGenerationService;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.dto.UpdateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.service.TaskTemplateService;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class TaskTemplateUpdatePersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TaskTemplateService service;

    @Autowired
    private AuthUserService auth;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private Clock clock;

    @Autowired
    private TaskGenerationService generation;

    @Autowired
    private TaskReadService taskReads;

    // 종료 과정도 갱신하고 보관·완료는 보존하며 실제 버전·불일치·감사를 함께 저장
    @Test
    void updatesExistingTasksAndPreservesCompletedAndArchivedCourses() {
        var fixture = fixture();
        var template = template(fixture, ReferenceType.COURSE_START);
        var today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        var ended = course(fixture, today.minusDays(30), today.minusDays(1));
        var active = course(fixture, today, today.plusDays(10));
        var completed = course(fixture, today, today.plusDays(10));
        var archived = course(fixture, today, today.plusDays(10));
        ReflectionTestUtils.setField(archived, "deletedAt", clock.instant());
        var endedTask = task(ended, template);
        task(active, template);
        var done = task(completed, template);
        done.complete();
        var archivedTask = task(archived, template);
        em.flush();
        var originalDeadline = done.getDueDate();
        long originalVersion = done.getVersion();
        long templateId = template.getId();
        long doneId = done.getId();
        long archivedId = archivedTask.getId();
        long endedId = endedTask.getId();
        em.clear();

        var updated = service.update(fixture.actor(), Long.toString(templateId), request("""
                {"version":0,"title":"변경 후", "defaultOffsetDays":3}
                """));
        assertEquals(1, updated.template().version());
        assertEquals(2, updated.template().revision());
        assertEquals(2, updated.recalculation().updatedTaskCount());
        assertEquals(1, updated.recalculation().preservedCompletedTaskCount());
        assertEquals(1, updated.recalculation().mismatchCount());
        em.flush();
        em.clear();
        assertEquals("변경 후", em.find(Task.class, endedId).getTitleSnapshot());
        assertEquals(1L, em.find(Task.class, endedId).getTemplateVersion());
        assertEquals("업무", em.find(Task.class, doneId).getTitleSnapshot());
        assertEquals("DONE", em.find(Task.class, doneId).getStatus());
        assertEquals(originalDeadline, em.find(Task.class, doneId).getDueDate());
        assertEquals(originalVersion, em.find(Task.class, doneId).getVersion());
        assertEquals("업무", em.find(Task.class, archivedId).getTitleSnapshot());
        assertEquals(0, em.find(Task.class, archivedId).getVersion());
        assertEquals(1L, em.createQuery("""
                select count(i) from TaskIssue i where i.task.template.id = :id
                and i.issueType = :type
                """, Long.class).setParameter("id", templateId)
                .setParameter("type", com.team1.portal.domain.task.entity.TaskIssue.Type.TEMPLATE_MISMATCH)
                .getSingleResult());
        assertEquals(1L, auditCount(templateId));

        var same = service.update(fixture.actor(), Long.toString(templateId), request("""
                {"version":1,"title":"변경 후"}
                """));
        assertEquals(1, same.template().version());
        assertEquals(2, same.template().revision());
        assertEquals(0, same.recalculation().updatedTaskCount());
        assertEquals(1L, auditCount(templateId));

        var disabled = service.update(fixture.actor(), Long.toString(templateId),
                request("{\"version\":1,\"isActive\":false}"));
        assertEquals(2, disabled.template().version());
        assertEquals(2, disabled.recalculation().supersededTaskCount());
        assertFalse(service.detail(fixture.actor(), Long.toString(templateId)).template().isActive());
        var inactive = service.list(fixture.actor(), fixture.business().getId().toString(), "inactive", 0, 20);
        assertEquals(List.of(Long.toString(templateId)), inactive.items().stream().map(value -> value.id()).toList());
        var enabled = service.update(fixture.actor(), Long.toString(templateId),
                request("{\"version\":2,\"isActive\":true}"));
        assertEquals(3, enabled.template().version());
        assertEquals(2, enabled.recalculation().createdTaskCount());
        assertEquals(1, enabled.recalculation().preservedCompletedTaskCount());
        em.flush();
        em.clear();
        assertTrue(em.find(Task.class, endedId).isSuperseded());
        assertFalse(em.find(Task.class, doneId).isSuperseded());
        assertFalse(em.find(Task.class, archivedId).isSuperseded());
        assertEquals(3L, auditCount(templateId));
    }

    // 상시 비활성화·재활성화 후에도 이전 task와 메모 원본을 삭제하거나 새 task로 옮기지 않음
    @Test
    void preservesAlwaysTaskAndMemoWhenTogglingActivation() {
        var fixture = fixture();
        var template = template(fixture, ReferenceType.ALWAYS);
        var today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        var task = task(course(fixture, today, today.plusDays(10)), template);
        var memo = new TaskMemo(task.getId(), fixture.user(), UserRoleType.ADMIN,
                new CreateTaskMemoRequest(UUID.randomUUID(), "이전 메모"), clock.instant());
        em.persist(memo);
        em.flush();
        long taskId = task.getId();
        long memoId = memo.getId();
        long templateId = template.getId();
        em.clear();
        var disabled = service.update(fixture.actor(), Long.toString(templateId),
                request("{\"version\":0,\"isActive\":false}"));
        assertEquals(1, disabled.recalculation().supersededTaskCount());
        var enabled = service.update(fixture.actor(), Long.toString(templateId),
                request("{\"version\":1,\"isActive\":true}"));
        assertEquals(1, enabled.recalculation().createdTaskCount());
        em.flush();
        em.clear();
        assertTrue(em.find(Task.class, taskId).isSuperseded());
        var saved = em.find(TaskMemo.class, memoId);
        assertEquals(taskId, saved.getTaskId());
        assertEquals("이전 메모", saved.getContent());
        var live = em.createQuery("select t from Task t where t.template.id = :id and t.superseded = false", Task.class)
                .setParameter("id", templateId).getSingleResult();
        assertNotEquals(taskId, live.getId());
        assertEquals(ReferenceType.ALWAYS, live.getReferenceTypeSnapshot());
    }

    // 템플릿 연결 해제·문서 삭제 뒤에도 할 일의 당시 연결을 보존하고 중복 연결은 막는다.
    @Test
    void preservesTaskDocumentSnapshotIndependentlyFromTemplateLinks() {
        var fixture = fixture();
        var template = template(fixture, ReferenceType.COURSE_START);
        var course = course(fixture, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 2, 1));
        var task = task(course, template);
        em.flush();
        String name = UUID.randomUUID().toString();
        long type = jdbc.queryForObject("INSERT INTO document_types (name) VALUES (?) RETURNING id", Long.class, name);
        long document = jdbc.queryForObject("""
                INSERT INTO documents (title, document_type_id, business_scope, source_type, external_url,
                    created_by, created_at, updated_at)
                VALUES (?, ?, 'ALL', 'LINK', 'https://example.com/manual', ?, now(), now()) RETURNING id
                """, Long.class, name, type, fixture.user().getId());
        jdbc.update("INSERT INTO task_template_documents (template_id, document_id) VALUES (?, ?)", template.getId(), document);
        jdbc.update("INSERT INTO task_documents (task_id, document_id) VALUES (?, ?)", task.getId(), document);
        jdbc.update("DELETE FROM task_template_documents WHERE template_id = ?", template.getId());
        jdbc.update("UPDATE documents SET deleted_at = now() WHERE id = ?", document);
        assertEquals(document, jdbc.queryForObject(
                "SELECT document_id FROM task_documents WHERE task_id = ?", Long.class, task.getId()
        ));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM task_template_documents WHERE template_id = ?", Integer.class, template.getId()
        ));
        assertThrows(DuplicateKeyException.class,
                () -> jdbc.update("INSERT INTO task_documents (task_id, document_id) VALUES (?, ?)", task.getId(), document));
    }

    // 문서만 바꿔도 TODO에 반영하고 완료 연결은 보존하며 삭제된 출처의 제목은 가린다.
    @Test
    void updatesTodoDocumentLinksAndPreservesCompletedHistory() {
        var fixture = fixture();
        var template = template(fixture, ReferenceType.COURSE_START);
        String name = UUID.randomUUID().toString();
        long type = jdbc.queryForObject("INSERT INTO document_types (name) VALUES (?) RETURNING id", Long.class, name);
        var ids = jdbc.queryForList("""
                INSERT INTO documents (title, document_type_id, business_scope, source_type, external_url,
                    created_by, created_at, updated_at)
                VALUES (?, ?, 'ALL', 'LINK', 'https://example.com/old', ?, now(), now()),
                       (?, ?, 'ALL', 'LINK', 'https://example.com/new', ?, now(), now()) RETURNING id
                """, Long.class, name + "-old", type, fixture.user().getId(), name + "-new", type, fixture.user().getId());
        template.getDocumentIds().add(ids.getFirst());
        var start = LocalDate.now(clock);
        var todo = task(course(fixture, start, start.plusDays(10)), template);
        var done = task(course(fixture, start, start.plusDays(10)), template);
        done.complete();
        em.flush();
        long version = template.getVersion();
        long templateId = template.getId();
        long todoId = todo.getId();
        long doneId = done.getId();
        em.clear();
        var updated = service.update(fixture.actor(), Long.toString(templateId), request(
                "{\"version\":" + version + ",\"documentIds\":[\"" + ids.getLast() + "\"]}"
        ));
        assertEquals(1, updated.recalculation().updatedTaskCount());
        assertEquals(1, updated.recalculation().mismatchCount());
        em.flush();
        em.clear();
        assertEquals(java.util.Set.of(ids.getLast()), em.find(Task.class, todoId).getDocumentIds());
        assertEquals(java.util.Set.of(ids.getFirst()), em.find(Task.class, doneId).getDocumentIds());
        jdbc.update("UPDATE documents SET deleted_at = now() WHERE id = ?", ids.getFirst());
        var historical = taskReads.detail(fixture.actor(), Long.toString(doneId)).task().documents().getFirst();
        assertEquals(ids.getFirst().toString(), historical.id());
        assertFalse(historical.available());
        assertNull(historical.title());
        assertTrue(taskReads.detail(fixture.actor(), Long.toString(todoId)).task().documents().getFirst().available());
        var cleared = service.update(fixture.actor(), Long.toString(templateId), request(
                "{\"version\":" + updated.template().version() + ",\"documentIds\":[]}"
        ));
        em.flush();
        em.clear();
        assertTrue(cleared.template().documentIds().isEmpty());
        assertTrue(em.find(Task.class, todoId).getDocumentIds().isEmpty());
        assertEquals(java.util.Set.of(ids.getFirst()), em.find(Task.class, doneId).getDocumentIds());
    }

    // 해당 템플릿의 실제 변경 감사 수 조회
    private long auditCount(long templateId) {
        return em.createQuery("select count(a) from AuditLog a where a.targetType = 'TEMPLATE' and a.targetId = :id",
                Long.class).setParameter("id", templateId).getSingleResult();
    }

    // 실제 JSON 역직렬화로 생략과 null을 구분한 수정 입력 준비
    private UpdateTemplateRequest request(String json) {
        return mapper.readValue(json, UpdateTemplateRequest.class);
    }

    // 서로 다른 테스트의 사업·영역·관리자를 독립적으로 준비
    private Fixture fixture() {
        String key = "template-" + UUID.randomUUID();
        var business = new Business(key, 0, true);
        var area = new Area(key, key, 0, true, false);
        var org = new OrgUnit(key, 0, true, false);
        var user = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, org);
        for (var value : List.of(business, area, org, user)) {
            em.persist(value);
        }
        em.persist(new UserRole(user, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        em.flush();
        return new Fixture(business, area, org, user, auth.currentUser(user.getId()).user());
    }

    // 필요한 기준 종류의 템플릿만 해당 사업에 저장
    private TaskTemplate template(Fixture fixture, ReferenceType type) {
        var template = new TaskTemplate(fixture.business(), fixture.area(), new CreateTemplateRequest(
                fixture.business().getId().toString(), fixture.area().getId().toString(), "T1", "업무", null,
                type, type == ReferenceType.ALWAYS ? null : 0, null, null, null, null, null,
                type != ReferenceType.ALWAYS, 0, null, null
        ));
        em.persist(template);
        return template;
    }

    // 종료·진행·보관 여부를 따로 설정할 독립 과정 준비
    private Course course(Fixture fixture, LocalDate start, LocalDate end) {
        var course = new Course(fixture.business(), fixture.org(), new CreateCourseRequest(
                fixture.business().getId().toString(), UUID.randomUUID().toString(), fixture.org().getId().toString(),
                "과정", start, end, null, List.of()
        ));
        em.persist(course);
        return course;
    }

    // 생성 시 스냅샷을 실제 계산 결과로 준비
    private Task task(Course course, TaskTemplate template) {
        generation.generate(course);
        return em.createQuery("select t from Task t where t.course.id = :courseId and t.template.id = :templateId", Task.class)
                .setParameter("courseId", course.getId()).setParameter("templateId", template.getId()).getSingleResult();
    }

    private record Fixture(
            Business business, // 고유 사업

            Area area, // 활성 영역

            OrgUnit org, // 과정 소속 조직

            User user, // 감사·메모를 남길 관리자

            AuthResponse.UserInfo actor // 실제 인증 서비스로 읽은 관리자 권한
    ) {
    }
}

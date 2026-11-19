package com.team1.portal.domain.task.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.CreateTaskMemoRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TaskContractPersistenceTest extends TaskContractPersistenceSupport {

    // 비활성 템플릿의 기존 완료도 현재 규칙으로 취소하고 원래 완료 이력·스냅샷은 보존
    @Test
    void cancelsInactiveTemplateTaskWithCurrentDeadlineAndPreservedOriginalHistory() throws Exception {
        var done = postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), "원본 완료"));
        var original = logs().getFirst();
        var originalId = original.getId();
        var originalSnapshot = mapper.readTree(original.getTaskSnapshot());
        var template = org.hibernate.Hibernate.unproxy(
                entityManager.find(TaskTemplate.class, task.getTemplate().getId()), TaskTemplate.class);
        ReflectionTestUtils.setField(template, "active", false);
        ReflectionTestUtils.setField(template, "defaultOffsetDays", 2);
        ReflectionTestUtils.setField(template, "longOffsetDays", null);
        ReflectionTestUtils.setField(template, "shortOffsetDays", null);
        ReflectionTestUtils.setField(template, "title", "변경된 업무");
        ReflectionTestUtils.setField(template, "requiresReview", false);
        entityManager.flush();

        var undone = postTask(admin, id(), "cancel-completion", new CancelTaskRequest(
                done.version(), UUID.randomUUID(), done.completionActionLogId(), "비활성 이후 취소"));

        entityManager.flush();
        entityManager.clear();
        var stored = entityManager.find(Task.class, task.getId());
        assertEquals("TODO", undone.status());
        assertEquals("TODO", stored.getStatus());
        assertEquals(course.getEndDate().plusDays(2), stored.getRawDueDate());
        assertEquals(2, stored.getOffsetDaysSnapshot());
        assertEquals("변경된 업무", stored.getTitleSnapshot());
        assertFalse(stored.isRequiresReviewSnapshot());
        assertFalse(stored.getTemplate().isActive());
        var history = logs();
        assertEquals(List.of("COMPLETE", "CANCEL_COMPLETION"), history.stream().map(TaskAction::getAction).toList());
        assertEquals(originalId, history.getLast().getTargetActionLogId());
        assertEquals(originalSnapshot, mapper.readTree(history.getFirst().getTaskSnapshot()));
        assertEquals("원본 완료", history.getFirst().getMemo());
    }

    // 기준 전환 뒤 완료·연결 확인 취소는 원래 스냅샷을 보존하고 현재 발생분과 재전송을 유지한다.
    @ParameterizedTest
    @CsvSource({"COURSE_START,true", "COURSE_START,false", "MONTH_END,true", "MONTH_END,false",
            "ALWAYS,true", "ALWAYS,false"})
    void cancelsHistoricalReferenceAndPreservesCurrentOccurrences(
            ReferenceType nextType, // 현재 템플릿 기준
            boolean active // 비활성 기준은 새 업무를 만들지 않음
    ) throws Exception {
        var done = postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), "전환 전 완료"));
        var reviewed = postTask(admin, id(), "review", new ReviewTaskRequest(done.version(), UUID.randomUUID(), "확인"));
        var original = logs().getFirst();
        var snapshot = mapper.readTree(original.getTaskSnapshot());
        var old = entityManager.find(Task.class, task.getId());
        var originalDeadline = old.getDeadlineAdjustment();
        var template = org.hibernate.Hibernate.unproxy(old.getTemplate(), TaskTemplate.class);
        ReflectionTestUtils.setField(template, "referenceType", nextType);
        ReflectionTestUtils.setField(template, "defaultOffsetDays", nextType == ReferenceType.ALWAYS ? null : 0);
        ReflectionTestUtils.setField(template, "longOffsetDays", null);
        ReflectionTestUtils.setField(template, "shortOffsetDays", null);
        ReflectionTestUtils.setField(template, "requiresReview", nextType != ReferenceType.ALWAYS);
        ReflectionTestUtils.setField(template, "active", active);
        entityManager.flush();
        var request = new CancelTaskRequest(reviewed.version(), UUID.randomUUID(),
                done.completionActionLogId(), "기준 전환 후 취소");
        var cancelled = postTask(admin, id(), "cancel-completion", request);
        entityManager.flush();
        entityManager.clear();

        assertTrue(cancelled.isReadOnly());
        assertEquals("TODO", cancelled.status());
        var stored = entityManager.find(Task.class, task.getId());
        assertTrue(stored.isSuperseded());
        assertEquals(ReferenceType.COURSE_END, stored.getReferenceTypeSnapshot());
        assertEquals(originalDeadline, stored.getDeadlineAdjustment());
        var successors = entityManager.createQuery("""
                select t from Task t where t.template.id = :id and t.superseded = false
                order by t.id
                """, Task.class).setParameter("id", template.getId()).getResultList();
        assertEquals(active, !successors.isEmpty());
        assertTrue(successors.stream().allMatch(value -> value.getReferenceTypeSnapshot() == nextType
                && "TODO".equals(value.getStatus())));
        assertEquals(successors.size() == 1 ? successors.getFirst().getId().toString() : null,
                cancelled.supersededByTaskId());
        var history = logs();
        assertEquals(List.of("COMPLETE", "REVIEW", "CANCEL_COMPLETION", "CANCEL_REVIEW"),
                history.stream().map(TaskAction::getAction).toList());
        assertEquals(snapshot, mapper.readTree(history.getFirst().getTaskSnapshot()));
        assertEquals("전환 전 완료", history.getFirst().getMemo());
        assertEquals(history.get(2).getId(), history.getLast().getCausedByActionLogId());
        var successorIds = successors.stream().map(Task::getId).toList();
        var replay = postTask(admin, id(), "cancel-completion", request);
        assertEquals(cancelled.version(), replay.version());
        assertEquals(cancelled.supersededByTaskId(), replay.supersededByTaskId());
        assertEquals(4, logs().size());
        assertEquals(successorIds, entityManager.createQuery("""
                select t.id from Task t where t.template.id = :id and t.superseded = false order by t.id
                """, Long.class).setParameter("id", template.getId()).getResultList());
    }

    // 같은 기준의 완료 취소는 다른 단일 기준의 보존 기록을 현재 후속 업무로 잘못 연결하지 않는다.
    @Test
    void ignoresHistoricalSingleReferenceWhenReopeningCurrentCompletion() throws Exception {
        var done = postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), null));
        var current = entityManager.find(Task.class, task.getId());
        var template = org.hibernate.Hibernate.unproxy(current.getTemplate(), TaskTemplate.class);
        ReflectionTestUtils.setField(template, "referenceType", ReferenceType.COURSE_START);
        var occurrence = new TaskScheduleCalculator().calculate(course.getStartDate(), course.getEndDate(),
                List.of(template), Set.of()).getFirst();
        var historical = new Task(current.getCourse(), template, occurrence.occurrence(), occurrence.cycle(),
                occurrence.offset(), occurrence.deadline());
        entityManager.persist(historical);
        historical.complete();
        entityManager.flush();
        ReflectionTestUtils.setField(template, "referenceType", ReferenceType.COURSE_END);
        entityManager.flush();
        var result = postTask(admin, id(), "cancel-completion", new CancelTaskRequest(
                done.version(), UUID.randomUUID(), done.completionActionLogId(), "현재 기준만 취소"));
        entityManager.flush();
        entityManager.clear();

        assertEquals("TODO", result.status());
        assertFalse(result.isReadOnly());
        assertNull(result.supersededByTaskId());
        var preserved = entityManager.find(Task.class, historical.getId());
        assertEquals("DONE", preserved.getStatus());
        assertEquals(ReferenceType.COURSE_START, preserved.getReferenceTypeSnapshot());
        assertFalse(preserved.isSuperseded());
        assertEquals(List.of("COMPLETE", "CANCEL_COMPLETION"), logs().stream().map(TaskAction::getAction).toList());
    }

    // 상시 메모는 공동 담당·리더·관리자별로 누적되고 재전송·페이지 조회에도 업무 상태를 바꾸지 않음
    @Test
    void memoApiAccumulatesActorsAndReplaysWithoutChangingTask() throws Exception {
        var target = alwaysTask(ownArea);
        entityManager.flush();
        String path = "/api/tasks/" + target.getId() + "/memos";
        var before = entityManager.find(Task.class, target.getId());
        long version = before.getVersion();
        var updatedAt = before.getUpdatedAt();
        var request = new CreateTaskMemoRequest(UUID.randomUUID(), " 첫 메모 ");
        String firstId = null;
        for (var actor : List.of(first, second, leader, admin)) {
            var body = actor == first ? request
                    : new CreateTaskMemoRequest(UUID.randomUUID(), "추가 메모");
            var result = mvc.perform(post(path).session(session(actor)).header("Origin", ORIGIN)
                            .contentType("application/json").content(mapper.writeValueAsString(body)))
                    .andExpect(status().isCreated()).andReturn();
            var response = mapper.readTree(result.getResponse().getContentAsString()).get("memo");
            String memoId = response.get("id").asString();
            assertEquals(path + "/" + memoId, result.getResponse().getHeader("Location"));
            assertEquals(actor.getId().toString(), response.get("actor").get("id").asString());
            assertEquals(actor == admin ? "ADMIN" : actor == leader ? "LEADER" : "ASSIGNEE",
                    response.get("actor").get("role").asString());
            assertEquals(FIXED_TIME, Instant.parse(response.get("createdAt").asString()));
            if (actor == first) {
                firstId = memoId;
                assertEquals("첫 메모", response.get("content").asString());
            }
        }
        mvc.perform(post(path).session(session(first)).header("Origin", ORIGIN)
                        .contentType("application/json").content(mapper.writeValueAsString(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memo.id").value(firstId));
        mvc.perform(get(path).session(session(second)).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.totalPages").value(4))
                .andExpect(jsonPath("$.items[0].actor.role").value("ADMIN"));
        mvc.perform(get(path).session(session(first)).param("page", "3").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(firstId));
        mvc.perform(get(path).session(session(first)).param("page", "4").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        entityManager.clear();
        var stored = entityManager.find(Task.class, target.getId());
        assertEquals("TODO", stored.getStatus());
        assertEquals(version, stored.getVersion());
        assertEquals(updatedAt, stored.getUpdatedAt());
        assertNull(stored.getDueDate());
        assertNull(stored.getRawDueDate());
        assertEquals(0L, entityManager.createQuery("select count(a) from TaskAction a where a.taskId = :id", Long.class)
                .setParameter("id", target.getId()).getSingleResult());
    }

    // 보관·대체 뒤 동일 요청은 현재 작성·조회 권한으로 재전송하고 신규 저장과 중복 생성은 차단
    @Test
    void memoApiReplaysAfterArchiveAndSupersessionWithCurrentPermissions() throws Exception {
        var target = alwaysTask(ownArea);
        entityManager.flush();
        String path = "/api/tasks/" + target.getId() + "/memos";
        var adminRequest = new CreateTaskMemoRequest(UUID.randomUUID(), "관리자 원본");
        var assigneeRequest = new CreateTaskMemoRequest(UUID.randomUUID(), "담당자 원본");
        String adminBody = mapper.writeValueAsString(adminRequest);
        String assigneeBody = mapper.writeValueAsString(assigneeRequest);
        var saved = mvc.perform(post(path).session(session(admin)).header("Origin", ORIGIN)
                        .contentType("application/json").content(adminBody))
                .andExpect(status().isCreated()).andReturn();
        String adminMemoId = mapper.readTree(saved.getResponse().getContentAsString())
                .get("memo").get("id").asString();
        var savedAssignee = mvc.perform(post(path).session(session(first)).header("Origin", ORIGIN)
                        .contentType("application/json").content(assigneeBody))
                .andExpect(status().isCreated()).andReturn();
        String assigneeMemoId = mapper.readTree(savedAssignee.getResponse().getContentAsString())
                .get("memo").get("id").asString();

        var managedTask = org.hibernate.Hibernate.unproxy(entityManager.find(Task.class, target.getId()), Task.class);
        ReflectionTestUtils.setField(managedTask, "superseded", true);
        entityManager.flush();
        long version = managedTask.getVersion();
        mvc.perform(post(path).session(session(admin)).header("Origin", ORIGIN)
                        .contentType("application/json").content(adminBody))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memo.id").value(adminMemoId));
        mvc.perform(post(path).session(session(first)).header("Origin", ORIGIN)
                        .contentType("application/json").content(assigneeBody))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memo.id").value(assigneeMemoId));
        String newBody = mapper.writeValueAsString(new CreateTaskMemoRequest(UUID.randomUUID(), "신규 메모"));
        assertMemoRejected(admin, path, newBody, 409);

        var managedCourse = org.hibernate.Hibernate.unproxy(entityManager.find(Course.class, course.getId()), Course.class);
        ReflectionTestUtils.setField(managedCourse, "deletedAt", FIXED_TIME);
        entityManager.flush();
        mvc.perform(post(path).session(session(admin)).header("Origin", ORIGIN)
                        .contentType("application/json").content(adminBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memo.id").value(adminMemoId))
                .andExpect(jsonPath("$.memo.actor.id").value(admin.getId().toString()))
                .andExpect(jsonPath("$.memo.actor.role").value("ADMIN"));
        assertMemoRejected(first, path, assigneeBody, 403);
        assertMemoRejected(admin, path, newBody, 409);
        assertMemoRejected(admin, path, mapper.writeValueAsString(
                new CreateTaskMemoRequest(adminRequest.requestId(), "변경한 내용")), 409);

        entityManager.clear();
        var stored = entityManager.find(Task.class, target.getId());
        assertEquals("TODO", stored.getStatus());
        assertEquals(version, stored.getVersion());
        assertEquals(2L, entityManager.createQuery("select count(m) from TaskMemo m where m.taskId = :id", Long.class)
                .setParameter("id", target.getId()).getSingleResult());
    }

    // 상시 메모의 입력·현재 권한·요청 재사용·보관·대체·일반 업무 제한을 실제 API에서 검증
    @Test
    void memoApiRejectsInvalidInputAndReadOnlyAccess() throws Exception {
        var target = alwaysTask(ownArea);
        var other = alwaysTask(auditArea);
        var managedArea = org.hibernate.Hibernate.unproxy(entityManager.find(Area.class, ownArea.getId()), Area.class);
        ReflectionTestUtils.setField(managedArea, "allowCrossAreaView", true);
        entityManager.flush();
        String path = "/api/tasks/" + target.getId() + "/memos";
        String otherPath = "/api/tasks/" + other.getId() + "/memos";
        var request = new CreateTaskMemoRequest(UUID.randomUUID(), "원본");
        var body = mapper.writeValueAsString(request);
        mvc.perform(post(path).session(session(first)).header("Origin", ORIGIN)
                        .contentType("application/json").content(body)).andExpect(status().isCreated());
        mvc.perform(get(otherPath).session(session(first)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        for (String invalid : List.of("{}", "{\"requestId\":\"bad\",\"content\":\"내용\"}",
                mapper.writeValueAsString(new CreateTaskMemoRequest(UUID.randomUUID(), "  ")),
                mapper.writeValueAsString(new CreateTaskMemoRequest(UUID.randomUUID(), "가".repeat(2001))))) {
            mvc.perform(post(path).session(session(first)).header("Origin", ORIGIN)
                            .contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        for (String query : List.of("page=-1", "size=0", "size=101", "page=2147483647&size=100")) {
            mvc.perform(get(path + "?" + query).session(session(first))).andExpect(status().isBadRequest());
        }
        mvc.perform(post(path).header("Origin", ORIGIN).contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).session(session(first)).contentType("application/json").content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        assertMemoRejected(viewer, path, body, 403);
        assertMemoRejected(first, otherPath, body, 403);
        assertMemoRejected(second, path, body, 409);
        assertMemoRejected(admin, otherPath, body, 409);
        assertMemoRejected(first, path, mapper.writeValueAsString(
                new CreateTaskMemoRequest(request.requestId(), "변경")), 409);
        assertMemoRejected(admin, "/api/tasks/" + id() + "/memos", body, 409);
        mvc.perform(get("/api/tasks/" + id() + "/memos").session(session(admin)))
                .andExpect(status().isConflict());
        assertMemoRejected(admin, "/api/tasks/9223372036854775807/memos", body, 404);
        assertMemoRejected(admin, "/api/tasks/0/memos", body, 400);
        var managedTask = org.hibernate.Hibernate.unproxy(entityManager.find(Task.class, target.getId()), Task.class);
        ReflectionTestUtils.setField(managedTask, "superseded", true);
        entityManager.flush();
        assertMemoRejected(admin, path, body, 409);
        ReflectionTestUtils.setField(managedTask, "superseded", false);
        var managedCourse = org.hibernate.Hibernate.unproxy(entityManager.find(Course.class, course.getId()), Course.class);
        ReflectionTestUtils.setField(managedCourse, "deletedAt", FIXED_TIME);
        entityManager.flush();
        assertMemoRejected(admin, path, body, 409);
        mvc.perform(get(path).session(session(first))).andExpect(status().isForbidden());
        mvc.perform(get(path).session(session(admin))).andExpect(status().isOk());
        ReflectionTestUtils.setField(managedCourse, "deletedAt", null);
        var managedOrg = org.hibernate.Hibernate.unproxy(entityManager.find(OrgUnit.class, ownOrg.getId()), OrgUnit.class);
        ReflectionTestUtils.setField(managedOrg, "closed", true);
        entityManager.flush();
        assertMemoRejected(first, path, body, 403);
        ReflectionTestUtils.setField(managedOrg, "closed", false);
        entityManager.createQuery("delete from CourseAssignee a where a.user.id = :user and a.course.id = :course")
                .setParameter("user", first.getId()).setParameter("course", course.getId()).executeUpdate();
        assertMemoRejected(first, path, body, 403);
        entityManager.clear();
        assertEquals(1L, entityManager.createQuery("select count(m) from TaskMemo m where m.taskId = :id", Long.class)
                .setParameter("id", target.getId()).getSingleResult());
    }


    // 업무 상태와 분리된 상시 메모 시험용 업무 생성
    private Task alwaysTask(Area area) {
        var business = entityManager.find(Business.class, course.getBusiness().getId());
        var template = persist(new TaskTemplate(business, entityManager.find(Area.class, area.getId()),
                new CreateTemplateRequest(business.getId().toString(), area.getId().toString(),
                        UUID.randomUUID().toString(), "상시 메모", null, ReferenceType.ALWAYS,
                        null, null, null, null, null, null, false, 0, List.of(), List.of())));
        return persist(new Task(entityManager.find(Course.class, course.getId()), template, 0, null, null, null));
    }


    // 실제 메모 API의 거부 응답과 공통 오류 코드를 함께 검사
    private void assertMemoRejected(
            User actor, // 현재 세션 계정
            String path, // 메모 API 경로
            String body, // 전송할 JSON
            int expectedStatus // 기대 HTTP 오류 상태
    ) throws Exception {
        mvc.perform(post(path).session(session(actor)).header("Origin", ORIGIN)
                        .contentType("application/json").content(body))
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.code").value(switch (expectedStatus) {
                    case 400 -> "VALIDATION_ERROR";
                    case 403 -> "ACCESS_DENIED";
                    case 404 -> "NOT_FOUND";
                    default -> "CONFLICT";
                }));
    }
}

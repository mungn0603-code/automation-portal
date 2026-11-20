package com.team1.portal.domain.template;

import com.team1.portal.domain.task.dto.CreateTaskMemoRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskMemo;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.tag.dto.UpdateTagRequest;
import com.team1.portal.domain.tag.service.TagChangeService;
import org.springframework.beans.factory.annotation.Autowired;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.ZoneId;
import java.util.List;
import java.util.Arrays;
import java.util.stream.Stream;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class TaskTemplateUpdatePersistenceTest extends TemplatePersistenceSupport {
    @Autowired
    private TagChangeService tagChanges;

    // 실제 변경 API 서비스의 모든 전환·복귀에서 완료·메모·보관 원본과 동일 요청의 무변경을 검증한다.
    @ParameterizedTest
    @MethodSource("referenceTransitions")
    void changesAndReturnsReferenceWithoutLosingHistory(
            ReferenceType beforeType, // 최초 생성 기준
            ReferenceType nextType // 변경할 다른 기준
    ) {
        var fixture = fixture();
        var template = template(fixture, beforeType);
        var start = LocalDate.of(2027, 1, 1);
        var end = LocalDate.of(2027, 3, 31);
        var pending = course(fixture, start, end);
        var historyCourse = course(fixture, start, end);
        var archived = course(fixture, start, end);
        em.flush();
        for (var course : List.of(pending, historyCourse, archived)) {
            generation.generate(course);
        }
        var original = em.createQuery("select t from Task t where t.template.id = :id order by t.id", Task.class)
                .setParameter("id", template.getId()).getResultList();
        var preserved = original.stream().filter(task -> task.getCourse().getId().equals(historyCourse.getId()))
                .findFirst().orElseThrow();
        TaskMemo memo = null;
        if (beforeType == ReferenceType.ALWAYS) {
            memo = new TaskMemo(preserved.getId(), fixture.user(), UserRoleType.ADMIN,
                    new CreateTaskMemoRequest(UUID.randomUUID(), "기준 전환 전 상시 메모"),
                    clock.instant().truncatedTo(ChronoUnit.MICROS));
            em.persist(memo);
        } else {
            preserved.complete();
            preserved.review();
        }
        archived.archive(clock.instant());
        em.flush();
        long templateId = template.getId();
        long preservedId = preserved.getId();
        long preservedVersion = preserved.getVersion();
        var deadline = preserved.getDeadlineAdjustment();
        var archiveVersions = original.stream().filter(task -> task.getCourse().getId().equals(archived.getId()))
                .collect(java.util.stream.Collectors.toMap(Task::getId, Task::getVersion));
        em.clear();

        var changed = service.update(fixture.actor(), Long.toString(templateId), request(referencePatch(0, nextType)));
        assertEquals(nextType, changed.template().referenceType());
        assertEquals(1, changed.template().version());
        assertEquals(2, changed.template().revision());
        assertEquals(2 * (nextType == ReferenceType.MONTH_END ? 3 : 1), changed.recalculation().createdTaskCount());
        assertEquals(beforeType == ReferenceType.ALWAYS ? 0 : 1, changed.recalculation().preservedCompletedTaskCount());
        assertEquals(beforeType == ReferenceType.ALWAYS ? 0 : 1, changed.recalculation().mismatchCount());
        assertEquals(2 * (beforeType == ReferenceType.MONTH_END ? 3 : 1)
                - (beforeType == ReferenceType.ALWAYS ? 0 : 1), changed.recalculation().supersededTaskCount());
        em.clear();
        var saved = em.find(Task.class, preservedId);
        assertEquals(beforeType, saved.getReferenceTypeSnapshot());
        assertEquals(deadline, saved.getDeadlineAdjustment());
        assertEquals(beforeType == ReferenceType.ALWAYS, saved.isSuperseded());
        assertEquals(beforeType == ReferenceType.ALWAYS ? "TODO" : "REVIEWED", saved.getStatus());
        if (beforeType != ReferenceType.ALWAYS) {
            assertEquals(preservedVersion, saved.getVersion());
        }
        var current = em.createQuery("""
                select t from Task t where t.template.id = :id and t.superseded = false
                  and t.course.deletedAt is null order by t.id
                """, Task.class).setParameter("id", templateId).getResultList();
        var versions = current.stream().collect(java.util.stream.Collectors.toMap(Task::getId, Task::getVersion));
        var same = service.update(fixture.actor(), Long.toString(templateId),
                request(referencePatch(changed.template().version(), nextType)));
        assertEquals(changed.template().version(), same.template().version());
        assertEquals(0, same.recalculation().createdTaskCount());
        assertEquals(0, same.recalculation().updatedTaskCount());
        assertEquals(0, same.recalculation().mismatchCount());
        assertEquals(1L, auditCount(templateId));
        em.clear();
        versions.forEach((id, version) -> assertEquals(version, em.find(Task.class, id).getVersion()));

        var returned = service.update(fixture.actor(), Long.toString(templateId),
                request(referencePatch(same.template().version(), beforeType)));
        assertEquals(beforeType, returned.template().referenceType());
        assertEquals(2, returned.template().version());
        assertEquals(3, returned.template().revision());
        em.clear();
        assertEquals(2L, auditCount(templateId));
        long live = em.createQuery("""
                select count(t) from Task t where t.template.id = :id and t.superseded = false
                  and t.course.deletedAt is null and t.referenceTypeSnapshot = :type
                """, Long.class).setParameter("id", templateId).setParameter("type", beforeType).getSingleResult();
        assertEquals(2 * (beforeType == ReferenceType.MONTH_END ? 3 : 1), live);
        if (memo != null) {
            var savedMemo = em.find(TaskMemo.class, memo.getId());
            assertEquals(preservedId, savedMemo.getTaskId());
            assertEquals("기준 전환 전 상시 메모", savedMemo.getContent());
            assertEquals(memo.getCreatedAt(), savedMemo.getCreatedAt());
            assertTrue(em.find(Task.class, preservedId).isSuperseded());
        } else {
            assertEquals("REVIEWED", em.find(Task.class, preservedId).getStatus());
            assertEquals(preservedVersion, em.find(Task.class, preservedId).getVersion());
        }
        archiveVersions.forEach((id, version) -> {
            var task = em.find(Task.class, id);
            assertEquals(version, task.getVersion());
            assertEquals(beforeType, task.getReferenceTypeSnapshot());
            assertFalse(task.isSuperseded());
        });
    }

    // 네 기준 종류 사이의 서로 다른 전환 방향을 각각 제공한다.
    private static Stream<Arguments> referenceTransitions() {
        return Arrays.stream(ReferenceType.values()).flatMap(before ->
                Arrays.stream(ReferenceType.values()).filter(after -> before != after)
                        .map(after -> Arguments.of(before, after)));
    }

    // 전환 뒤 최종 설정을 명시하며 상시에는 모든 오프셋과 확인 필요 여부를 해제한다.
    private static String referencePatch(long version, ReferenceType type) {
        return """
                {"version":%d,"referenceType":"%s","defaultOffsetDays":%s,
                 "longOffsetDays":null,"shortOffsetDays":null,"requiresReview":%s}
                """.formatted(version, type, type == ReferenceType.ALWAYS ? "null" : "0",
                type != ReferenceType.ALWAYS);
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

    // 태그 생성·복사·해제의 실제 저장과 완료 스냅샷 보존을 확인한다.
    @Test
    void persistsTemplateTagLinksAndClearsOnlyWhenRequested() {
        var fixture = fixture();
        long tagId = jdbc.queryForObject("INSERT INTO tags (business_id, name) VALUES (?, ?) RETURNING id",
                Long.class, fixture.business().getId(), "정산");
        var created = service.create(fixture.actor(), new CreateTemplateRequest(
                fixture.business().getId().toString(), fixture.area().getId().toString(), "TAG-TEST", "태그 업무",
                null, ReferenceType.COURSE_START, 0, null, null, null, null, null, false, 0,
                List.of(Long.toString(tagId)), List.of()
        )).template();
        assertEquals(List.of(Long.toString(tagId)), created.tagIds());
        em.flush();
        em.clear();
        var saved = em.find(TaskTemplate.class, Long.valueOf(created.id()));
        assertEquals("정산", saved.getTags().iterator().next().getName());
        long version = saved.getVersion();
        var start = LocalDate.now(clock);
        var todo = task(course(fixture, start, start.plusDays(10)), saved);
        var completed = task(course(fixture, start, start.plusDays(10)), saved);
        completed.complete();
        em.flush();
        long todoId = todo.getId();
        long completedId = completed.getId();
        long completedVersion = completed.getVersion();
        assertEquals(Map.of(tagId, "정산"), todo.getTagNamesSnapshot());
        var unchanged = service.update(fixture.actor(), created.id(), request(
                "{\"version\":" + version + ",\"title\":\"태그 업무\"}"
        ));
        assertEquals(version, unchanged.template().version());
        assertEquals(created.tagIds(), unchanged.template().tagIds());
        var renamed = tagChanges.update(fixture.actor(), Long.toString(tagId), mapper.readValue(
                "{\"version\":0,\"name\":\"변경 후\"}", UpdateTagRequest.class
        ));
        assertEquals(1, renamed.tag().version());
        assertEquals(1, renamed.recalculation().updatedTaskCount());
        em.flush();
        em.clear();
        assertEquals(Map.of(tagId, "변경 후"), em.find(Task.class, todoId).getTagNamesSnapshot());
        assertEquals(Map.of(tagId, "정산"), em.find(Task.class, completedId).getTagNamesSnapshot());
        version = em.find(TaskTemplate.class, Long.valueOf(created.id())).getVersion();
        var inactive = tagChanges.update(fixture.actor(), Long.toString(tagId), mapper.readValue(
                "{\"version\":1,\"isActive\":false}", UpdateTagRequest.class
        ));
        assertFalse(inactive.tag().isActive());
        assertEquals(0, inactive.recalculation().updatedTaskCount());
        var cleared = service.update(fixture.actor(), created.id(), request(
                "{\"version\":" + version + ",\"tagIds\":[]}"
        ));
        em.flush();
        em.clear();
        assertTrue(cleared.template().tagIds().isEmpty());
        assertTrue(em.find(TaskTemplate.class, Long.valueOf(created.id())).getTags().isEmpty());
        assertTrue(em.find(Task.class, todoId).getTagNamesSnapshot().isEmpty());
        assertEquals(Map.of(tagId, "정산"), em.find(Task.class, completedId).getTagNamesSnapshot());
        assertEquals(completedVersion, em.find(Task.class, completedId).getVersion());
        assertEquals(1, cleared.recalculation().updatedTaskCount());
        assertEquals(0, cleared.recalculation().deadlineChangedTaskCount());
        assertEquals(1, cleared.recalculation().preservedCompletedTaskCount());
        assertEquals(1, cleared.recalculation().mismatchCount());
        assertEquals(1L, auditCount(Long.parseLong(created.id())));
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

}

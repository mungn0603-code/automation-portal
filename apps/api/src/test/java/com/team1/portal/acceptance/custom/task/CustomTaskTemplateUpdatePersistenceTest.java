package com.team1.portal.acceptance.custom.task;

import com.team1.portal.domain.task.dto.TaskIssueQuery;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.task.service.TaskIssueReadService;
import com.team1.portal.domain.template.TemplatePersistenceSupport;
import com.team1.portal.domain.template.entity.ReferenceType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CustomTaskTemplateUpdatePersistenceTest extends TemplatePersistenceSupport {
    @Autowired
    private TaskIssueReadService issueReads;

    // T012: 템플릿 변경의 미완료 반영·완료 보존·불일치 저장과 조회를 검증하며 화면·메신저 알림은 별도 확인한다.
    // 템플릿을 바꾼 뒤 기존 과정 - 미완료 할 일에 바뀐 내용 적용, 완료 건이 바뀐 내용과 맞지 않으면 알림
    @Test
    void T012_updatesTodoAndPreservesCompletedTemplateSnapshots() {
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
                .setParameter("type", TaskIssue.Type.TEMPLATE_MISMATCH)
                .getSingleResult());
        var issuePage = issueReads.visibleList(fixture.actor(), new TaskIssueQuery(
                fixture.business().getId().toString(), completed.getId().toString(),
                TaskIssue.Type.TEMPLATE_MISMATCH, null, 0, 20));
        assertEquals(1L, issuePage.totalElements());
        var mismatch = issuePage.items().getFirst();
        assertEquals(Long.toString(doneId), mismatch.taskId());
        assertNull(mismatch.resolvedAt());
        var detail = issueReads.visibleDetail(fixture.actor(), mismatch.id());
        assertEquals("업무", detail.details().path("before").path("title").asString());
        assertEquals(1, detail.details().path("expected").size());
        assertEquals(originalVersion, em.find(Task.class, doneId).getVersion());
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

}

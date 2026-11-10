package com.team1.portal.acceptance.custom.task;

import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
import com.team1.portal.domain.user.entity.UserRoleType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CustomTaskActionsTest extends TaskContractPersistenceSupport {

    // T013·T014·T033: API 완료·재전송·공동 조회·리더 취소·재완료와 실제 DB 이력 검증
    // 완료 시 처리자, 시각, 메모 저장 - 세 값이 모두 기록됨
    // 담당자가 완료 → 리더가 완료 취소 → 담당자가 다시 완료 - 기록이 3건 쌓이고 삭제되는 기록 없음
    // 같은 영역 담당자 2명 중 1명이 완료 - 할 일 완료, 처리자 기록
    @Test
    void T013_T014_T033_completeCancelAndRecompleteThroughApi() throws Exception {
        var request = new CompleteTaskRequest(0L, UUID.randomUUID(), " 첫 완료 ");
        var done = postTask(first, id(), "complete", request);
        assertEquals("DONE", done.status());
        assertEquals(1, done.version());
        assertEquals(first.getId().toString(), done.completedBy().id());
        assertEquals(FIXED_TIME, done.completedAt());
        assertEquals(done, postTask(first, id(), "complete", request));
        entityManager.flush();
        entityManager.clear();
        var original = logs().getFirst();
        assertEquals(1, logs().size());
        assertEquals("첫 완료", original.getMemo());
        assertEquals(UserRoleType.ASSIGNEE, original.getActorRole());
        assertEquals(0L, original.getRequestVersion());
        var originalId = original.getId();
        var originalSnapshot = mapper.readTree(original.getTaskSnapshot());
        assertEquals(id(), originalSnapshot.get("id").asString());
        assertEquals("TODO", originalSnapshot.get("status").asString());
        assertEquals(done.dueDate().toString(), originalSnapshot.get("dueDate").asString());
        var firstView = getTask(first);
        var secondView = getTask(second);
        assertEquals(firstView, secondView);
        assertEquals(first.getId().toString(), secondView.completedBy().id());
        assertEquals(Set.of(first.getId().toString(), second.getId().toString()),
                secondView.assignees().stream().map(value -> value.id())
                        .collect(java.util.stream.Collectors.toSet()));
        var undone = postTask(leader, id(), "cancel-completion",
                new CancelTaskRequest(done.version(), UUID.randomUUID(), done.completionActionLogId(), "취소"));
        var completedAgain = postTask(second, id(), "complete",
                new CompleteTaskRequest(undone.version(), UUID.randomUUID(), "재완료"));
        entityManager.flush();
        entityManager.clear();
        var logs = logs();
        assertEquals(List.of("COMPLETE", "CANCEL_COMPLETION", "COMPLETE"),
                logs.stream().map(TaskAction::getAction).toList());
        assertEquals(originalId, logs.getFirst().getId());
        assertEquals(originalId, logs.get(1).getTargetActionLogId());
        assertEquals(UserRoleType.LEADER, logs.get(1).getActorRole());
        assertEquals(leader.getId(), logs.get(1).getActorId());
        assertEquals(FIXED_TIME, logs.get(1).getCreatedAt());
        assertEquals("취소", logs.get(1).getMemo());
        assertEquals(second.getId(), logs.get(2).getActorId());
        assertEquals(originalSnapshot, mapper.readTree(logs.getFirst().getTaskSnapshot()));
        assertEquals("DONE", completedAgain.status());
        assertEquals(3, completedAgain.version());
        assertEquals(second.getId().toString(), completedAgain.completedBy().id());
        assertEquals(logs.get(2).getId().toString(), completedAgain.completionActionLogId());
    }

    // T035: 담당 배정을 교체하면 현재 TODO 담당자는 바뀌고 원래 완료 처리자·이력은 유지
    @Test
    void T035_assignmentApiMovesTodoAndKeepsCompletionHistory() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-11-10T00:00:00Z"));
        var pending = additionalEndTask();
        postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), "원래 담당 완료"));
        entityManager.clear();
        var originalLog = logs().getFirst();
        String snapshot = originalLog.getTaskSnapshot();
        mvc.perform(put("/api/admin/courses/" + course.getId() + "/assignees")
                        .session(session(admin)).header("Origin", ORIGIN).contentType("application/json")
                        .content("{\"version\":0,\"assignees\":[{\"areaId\":\"" + ownArea.getId()
                                + "\",\"userIds\":[\"" + second.getId() + "\"]}]}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/tasks/" + pending.getId()).session(session(second)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.task.assignees[0].id").value(second.getId().toString()))
                .andExpect(jsonPath("$.task.assignees.length()").value(1));
        entityManager.clear();
        assertEquals("TODO", entityManager.find(Task.class, pending.getId()).getStatus());
        assertEquals("DONE", entityManager.find(Task.class, task.getId()).getStatus());
        assertEquals(1, logs().size());
        assertEquals(first.getId(), logs().getFirst().getActorId());
        assertEquals(snapshot, logs().getFirst().getTaskSnapshot());
    }
}

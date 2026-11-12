package com.team1.portal.acceptance.common.course;

import com.team1.portal.domain.course.dto.ApplyCourseImportRequest;
import com.team1.portal.domain.course.dto.CourseImportResponse;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
import com.team1.portal.domain.user.entity.UserRoleType;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CommonCourseScheduleTest extends TaskContractPersistenceSupport {

    // C01: 종료일+1 업무 두 건 중 미완료만 12/31로 재계산하고 완료 12/24·이력 한 건 유지
    @Test
    void C01_scheduleApiRecalculatesOnlyTodoAndRecordsHistory() throws Exception {
        assertCommonEndDateChange(false);
    }

    // C02: 실제 일정 변경 API 뒤 완료 취소 시 새 마감과 연결 확인 해제 검증
    // C01의 완료 건을 완료 취소 - 리더 확인이 있었다면 함께 해제, 취소 기록 남음, 마감은 새 일정 기준(12/31)으로 다시 표시
    @Test
    void C02_cancellationUsesDecember31AndPreservesCompletionSnapshot() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-11-10T00:00:00Z"));
        var done = postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), null));
        assertEquals(LocalDate.of(2026, 12, 24), done.dueDate());
        var reviewed = postTask(leader, id(), "review",
                new ReviewTaskRequest(done.version(), UUID.randomUUID(), null));
        var originalSnapshot = mapper.readTree(logs().getFirst().getTaskSnapshot());
        mvc.perform(patch("/api/courses/" + course.getId() + "/schedule")
                        .session(session(admin)).header("Origin", ORIGIN).contentType("application/json")
                        .content("{\"version\":0,\"endDate\":\"2026-12-30\"}"))
                .andExpect(status().isOk());
        entityManager.clear();
        assertEquals(LocalDate.of(2026, 12, 30), entityManager.find(Course.class, course.getId()).getEndDate());
        var request = new CancelTaskRequest(
                reviewed.version(), UUID.randomUUID(), done.completionActionLogId(), "완료 취소");
        var result = postTask(admin, id(), "cancel-completion", request);
        assertEquals("TODO", result.status());
        assertEquals(reviewed.version() + 1, result.version());
        assertEquals(LocalDate.of(2026, 12, 31), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 12, 31), result.dueDate());
        assertNull(result.reviewedBy());
        assertNull(result.completedBy());
        entityManager.clear();
        var logs = logs();
        assertEquals(4, logs.size());
        var rootCancellation = logs.get(2);
        var linkedCancellation = logs.get(3);
        assertEquals("CANCEL_COMPLETION", rootCancellation.getAction());
        assertEquals("CANCEL_REVIEW", linkedCancellation.getAction());
        assertEquals(rootCancellation.getId(), linkedCancellation.getCausedByActionLogId());
        assertEquals(Long.valueOf(done.completionActionLogId()), rootCancellation.getTargetActionLogId());
        assertEquals(Long.valueOf(reviewed.reviewActionLogId()), linkedCancellation.getTargetActionLogId());
        assertEquals(request.requestId(), rootCancellation.getRequestId());
        assertNull(linkedCancellation.getRequestId());
        for (var log : List.of(rootCancellation, linkedCancellation)) {
            assertEquals(admin.getId(), log.getActorId());
            assertEquals(UserRoleType.ADMIN, log.getActorRole());
            assertEquals(clock.instant(), log.getCreatedAt());
            assertEquals("완료 취소", log.getMemo());
        }
        assertEquals("2026-12-24", mapper.readTree(logs.getFirst().getTaskSnapshot()).get("dueDate").asString());
        assertEquals("2026-12-25", mapper.readTree(logs.getFirst().getTaskSnapshot()).get("rawDueDate").asString());
        assertEquals(originalSnapshot, mapper.readTree(logs.getFirst().getTaskSnapshot()));
        assertEquals(result, postTask(admin, id(), "cancel-completion", request));
        var response = mvc.perform(get("/api/tasks/" + id() + "/actions")
                        .session(session(admin)).header("Origin", ORIGIN))
                .andExpect(status().isOk()).andReturn();
        var history = mapper.readTree(response.getResponse().getContentAsString());
        assertEquals(4, history.get("totalElements").asInt());
        var linked = history.get("items").get(0);
        assertEquals("CANCEL_REVIEW", linked.get("action").asString());
        assertEquals(rootCancellation.getId().toString(), linked.get("causedByActionLogId").asString());
        assertEquals(reviewed.reviewActionLogId(), linked.get("targetActionLogId").asString());
        assertEquals("ADMIN", linked.get("actor").get("role").asString());
    }

    // C04: CSV에서 종료일만 변경하면 변경 한 건으로 판정하고 C01과 같은 완료 보존·재계산 적용
    @Test
    void C04_csvEndDateChangeUsesSameScheduleRules() throws Exception {
        assertCommonEndDateChange(true);
    }

    // 두 진입 경로에 같은 운영 날짜·휴일·완료/미완료 조건을 적용
    private void assertCommonEndDateChange(boolean csv) throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-11-10T00:00:00Z"));
        var pending = additionalEndTask();
        var done = postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), "원본 완료"));
        assertEquals(LocalDate.of(2026, 12, 24), done.dueDate());
        if (csv) {
            var current = entityManager.find(Course.class, course.getId());
            String contents = "external_key,business,name,start_date,end_date,org_unit\n"
                    + String.join(",", current.getExternalKey(), current.getBusiness().getName(), current.getName(),
                    "2026-01-01", "2026-12-30", ownOrg.getName()) + "\n";
            var uploaded = mvc.perform(multipart("/api/admin/courses/import")
                            .file(new MockMultipartFile("file", "courses.csv", "text/csv", contents.getBytes(StandardCharsets.UTF_8)))
                            .param("businessId", current.getBusiness().getId().toString()).param("dryRun", "true")
                            .session(session(admin)).header("Origin", ORIGIN))
                    .andExpect(status().isOk()).andReturn();
            var preview = mapper.readValue(uploaded.getResponse().getContentAsString(), CourseImportResponse.class);
            assertEquals(1, preview.job().summary().changedCount());
            mvc.perform(post("/api/admin/imports/" + preview.job().id() + "/apply")
                            .session(session(admin)).header("Origin", ORIGIN).contentType("application/json")
                            .content(mapper.writeValueAsString(new ApplyCourseImportRequest(
                                    preview.job().version(), preview.job().requiredWarningKeys()))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.job.result.recalculation.preservedCompletedTaskCount").value(1));
        } else {
            mvc.perform(patch("/api/courses/" + course.getId() + "/schedule")
                            .session(session(admin)).header("Origin", ORIGIN).contentType("application/json")
                            .content("{\"version\":0,\"endDate\":\"2026-12-30\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.recalculation.preservedCompletedTaskCount").value(1));
        }
        entityManager.clear();
        assertEquals(1, entityManager.find(Course.class, course.getId()).getVersion());
        assertEquals(2, entityManager.find(Course.class, course.getId()).getScheduleRevision());
        assertEquals(LocalDate.of(2026, 12, 24), entityManager.find(Task.class, task.getId()).getDueDate());
        assertEquals("DONE", entityManager.find(Task.class, task.getId()).getStatus());
        assertEquals(LocalDate.of(2026, 12, 31), entityManager.find(Task.class, pending.getId()).getDueDate());
        mvc.perform(get("/api/courses/" + course.getId() + "/schedule-changes").session(session(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].source").value(csv ? "CSV_IMPORT" : "SCHEDULE_UPDATE"));
    }
}

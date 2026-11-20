package com.team1.portal.domain.audit;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
import com.team1.portal.domain.user.entity.User;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuditLogPersistenceTest extends TaskContractPersistenceSupport {

    // 두 기록의 필터·전체 건수·페이지 순서와 메모 비노출을 실제 조회에서 확인한다.
    @Test
    void readsTaskActionAndAuditOnOnePageSequence() throws Exception {
        postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), "검증용 완료 메모"));
        persist(new AuditLog(
                entityManager.getReference(User.class, admin.getId()), "TASK_TEST_EVENT", "TASK", task.getId(),
                "{\"memo\":\"검증용 변경 전 값\"}", "{\"memo\":\"검증용 변경 후 값\"}", FIXED_TIME.plusSeconds(1)
        ));
        entityManager.flush();

        mvc.perform(get("/api/admin/audit-logs").session(session(admin))
                        .param("targetType", "TASK").param("targetId", id()).param("size", "1")
                        .param("from", FIXED_TIME.toString()).param("to", FIXED_TIME.plusSeconds(2).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.items[0].source").value("AUDIT_LOG"))
                .andExpect(jsonPath("$.items[0].action").value("TASK_TEST_EVENT"))
                .andExpect(jsonPath("$.items[0].afterData").doesNotHaveJsonPath());

        mvc.perform(get("/api/admin/audit-logs").session(session(admin))
                        .param("targetType", "TASK").param("targetId", id())
                        .param("size", "1").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].source").value("TASK_ACTION"))
                .andExpect(jsonPath("$.items[0].action").value("COMPLETE"))
                .andExpect(jsonPath("$.items[0].targetId").value(id()))
                .andExpect(jsonPath("$.items[0].memo").doesNotHaveJsonPath());

        mvc.perform(get("/api/admin/audit-logs").session(session(admin))
                        .param("targetType", "TASK").param("targetId", id()).param("action", "COMPLETE")
                        .param("from", FIXED_TIME.toString()).param("to", FIXED_TIME.plusSeconds(1).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].actorId").value(first.getId().toString()));
    }
}

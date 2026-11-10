package com.team1.portal.acceptance.common.access;

import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CommonTaskAccessTest extends TaskContractPersistenceSupport {

    // P03·P05·T024·T031·T047: 세션 없는 토큰·VIEWER·미배정·자기 취소·열람 전용 관리자 요청 거부
    // P05는 일반 API가 토큰 헤더로 세션 인증을 대체하지 못하는 부분이며 토큰 발급·폐기는 제외
    // 열람 전용 계정이 완료 API 호출 - 거부
    // 서비스 토큰으로 완료 API(일반 API) 호출 - 거부
    // 담당자가 다른 사람에게 배정된 할 일을 완료 API로 직접 호출 - 거부 (화면에서 숨긴 것과 별개로 서버에서 막음)
    // 담당자가 자기 완료를 취소 시도 - 거부
    // 열람 전용 관리자가 과정 등록 API 호출 - 거부
    @Test
    void P03_P05_T024_T031_T047_apiRejectsUnauthorizedChangesWithoutSideEffects() throws Exception {
        var unassigned = account("unassigned-" + UUID.randomUUID(), "미배정 담당자");
        persist(new UserArea(unassigned, entityManager.find(Area.class, ownArea.getId())));
        persist(new UserRole(unassigned, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT,
                entityManager.find(OrgUnit.class, ownOrg.getId()), null, null));
        var viewerAdmin = account("viewer-admin-" + UUID.randomUUID(), "열람 전용 관리자");
        persist(new UserRole(viewerAdmin, UserRoleType.VIEWER, RoleScopeType.ALL,
                null, null, ViewerTargetRole.ADMIN));
        entityManager.flush();
        var done = postTask(first, id(), "complete",
                new CompleteTaskRequest(0L, UUID.randomUUID(), "권한 검사 전 원본"));
        var completeBody = mapper.writeValueAsString(
                new CompleteTaskRequest(done.version(), UUID.randomUUID(), "거부할 완료"));

        // 일반 API에는 사용자 세션이 필요하며 Bearer·서비스 토큰 헤더만으로 인증하지 않음
        mvc.perform(post("/api/tasks/" + id() + "/complete")
                        .header("Origin", ORIGIN)
                        .header("Authorization", "Bearer test-service-token")
                        .header("X-Service-Token", "test-service-token")
                        .contentType("application/json").content(completeBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        for (var actor : List.of(viewer, unassigned)) {
            mvc.perform(post("/api/tasks/" + id() + "/complete")
                            .session(session(actor)).header("Origin", ORIGIN)
                            .contentType("application/json").content(completeBody))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        mvc.perform(post("/api/tasks/" + id() + "/cancel-completion")
                        .session(session(first)).header("Origin", ORIGIN)
                        .contentType("application/json").content(mapper.writeValueAsString(
                                new CancelTaskRequest(done.version(), UUID.randomUUID(),
                                        done.completionActionLogId(), "자기 완료 취소"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        var create = new CreateCourseRequest(course.getBusiness().getId().toString(),
                UUID.randomUUID().toString(), ownOrg.getId().toString(), "등록 거부 과정",
                course.getStartDate(), course.getEndDate(), null, List.of());
        long courseCount = entityManager.createQuery("select count(c) from Course c", Long.class)
                .getSingleResult();
        mvc.perform(post("/api/admin/courses").session(session(viewerAdmin))
                        .header("Origin", ORIGIN).contentType("application/json")
                        .content(mapper.writeValueAsString(create)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        entityManager.flush();
        entityManager.clear();
        assertEquals(done, getTask(first));
        var stored = logs();
        assertEquals(1, stored.size());
        assertEquals("COMPLETE", stored.getFirst().getAction());
        assertEquals(first.getId(), stored.getFirst().getActorId());
        assertEquals("권한 검사 전 원본", stored.getFirst().getMemo());
        assertEquals(courseCount, entityManager.createQuery("select count(c) from Course c", Long.class)
                .getSingleResult());
    }
}

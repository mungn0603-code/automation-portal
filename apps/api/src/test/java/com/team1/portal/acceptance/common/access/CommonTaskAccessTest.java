package com.team1.portal.acceptance.common.access;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.integration.dto.ApiClientListResponse;
import com.team1.portal.domain.integration.dto.IssueApiClientRequest;
import com.team1.portal.domain.integration.dto.IssuedApiClientResponse;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.HttpHeaders;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CommonTaskAccessTest extends TaskContractPersistenceSupport {
    @Autowired
    private JdbcTemplate jdbc;

    // P01의 과정 요약 조회에서 같은 사업의 타 조직 과정 ID를 직접 지정해도 노출되지 않는지 검증한다.
    // 조직 단위 1 리더가 조직 단위 2 과정의 요약, 할 일, 확인 API 호출 - 거부 (전체 공개 조직 단위가 아니면)
    @Test
    void P01_leaderHomeCourseFilterDoesNotExposeAnotherOrgCourse() throws Exception {
        String key = UUID.randomUUID().toString();
        var orgLeader = account("p01-leader-" + key, "조직 단위 리더");
        persist(new UserRole(orgLeader, UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                entityManager.find(OrgUnit.class, ownOrg.getId()), LeaderType.ORG_UNIT, null));
        var foreignOrg = persist(new OrgUnit("P01 타 조직 " + key, 0, true, false));
        var business = course.getBusiness();
        String businessId = business.getId().toString();
        var foreignCourse = persist(new Course(business, foreignOrg, new CreateCourseRequest(
                businessId, key, foreignOrg.getId().toString(), "P01 타 조직 과정",
                course.getStartDate(), course.getEndDate(), null, List.of()
        )));
        entityManager.flush();

        String path = "/api/home/leader";
        String ownCourseId = course.getId().toString();
        String foreignCourseId = foreignCourse.getId().toString();
        mvc.perform(get(path).session(session(orgLeader))
                        .param("businessId", businessId).param("courseId", ownCourseId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.courses.items[0].course.id").value(ownCourseId));
        mvc.perform(get(path).session(session(admin))
                        .param("businessId", businessId).param("courseId", foreignCourseId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.courses.items[0].course.id").value(foreignCourseId));
        mvc.perform(get(path).session(session(orgLeader))
                        .param("businessId", businessId).param("courseId", foreignCourseId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.courses.items").isEmpty())
                .andExpect(jsonPath("$.courses.totalElements").value(0));
    }

    // P04: 실제 발급한 토큰으로 요약을 읽고 폐기 후 같은 요청이 거부되는지 확인한다.
    @Test
    void P04_revokedServiceTokenCannotReadCourseSummary() throws Exception {
        var issued = issueCourseSummaryToken();
        String businessId = course.getBusiness().getId().toString();
        String summary = "/api/integration/courses/" + course.getExternalKey() + "/summary";
        String authorization = "Bearer " + issued.token();
        var otherBusiness = persist(new Business("토큰 범위 밖 " + UUID.randomUUID(), 0, true));
        String otherKey = UUID.randomUUID().toString();
        persist(new Course(otherBusiness, ownOrg, new CreateCourseRequest(
                otherBusiness.getId().toString(), otherKey, ownOrg.getId().toString(), "토큰 범위 밖 과정",
                course.getStartDate(), course.getEndDate(), null, List.of()
        )));
        entityManager.flush();

        Long lastLogId = jdbc.queryForObject("SELECT coalesce(max(id), 0) FROM integration_call_logs", Long.class);
        mvc.perform(get(summary).session(session(admin)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_SERVICE_TOKEN"));
        mvc.perform(get(summary).header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.externalKey").value(course.getExternalKey()))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.overdue").value(1))
                .andExpect(jsonPath("$.done").value(0))
                .andExpect(jsonPath("$.nextDue").isEmpty());
        mvc.perform(get("/api/integration/courses/summary").param("business", businessId)
                        .header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].externalKey").value(course.getExternalKey()));
        mvc.perform(get("/api/integration/courses/summary").param("business", otherBusiness.getId().toString())
                        .header("Authorization", authorization))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/integration/courses/{externalKey}/summary", otherKey)
                        .header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(delete("/api/admin/api-clients/{id}", issued.id()).session(session(admin)).header("Origin", ORIGIN))
                .andExpect(status().isNoContent());
        mvc.perform(get(summary).header("Authorization", authorization))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_SERVICE_TOKEN"));

        // 폐기한 토큰도 관리자 목록에 남고 검증용 해시와 원문은 응답에 없다.
        var listing = mvc.perform(get("/api/admin/api-clients").session(session(admin)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn().getResponse().getContentAsString();
        var listed = mapper.readValue(listing, ApiClientListResponse.class).items().stream()
                .filter(item -> item.id().equals(issued.id()))
                .findFirst().orElseThrow();
        assertEquals(issued.name(), listed.name());
        assertEquals(issued.scope(), listed.scope());
        assertEquals(List.of(businessId), listed.businesses());
        assertEquals(issued.issuedAt(), listed.issuedAt());
        assertEquals(FIXED_TIME, listed.revokedAt());
        assertFalse(listing.contains(issued.token()));
        assertFalse(listing.contains("\"token\""));
        assertFalse(listing.contains("\"tokenHash\""));

        var logs = jdbc.query("""
                SELECT api_client_id, requested_at, http_method, endpoint, response_status
                FROM integration_call_logs WHERE id > ? ORDER BY id
                """, (row, index) -> {
            assertEquals(FIXED_TIME, row.getTimestamp("requested_at").toInstant());
            assertEquals("GET", row.getString("http_method"));
            return row.getString("api_client_id") + ":" + row.getString("endpoint") + ":" + row.getInt("response_status");
        }, lastLogId);
        assertEquals(List.of(
                "null:COURSE_DETAIL:401",
                issued.id() + ":COURSE_DETAIL:200",
                issued.id() + ":COURSE_LIST:200",
                issued.id() + ":COURSE_LIST:403",
                issued.id() + ":COURSE_DETAIL:404",
                issued.id() + ":COURSE_DETAIL:401"
        ), logs);
    }

    // P03·P05·T024·T031·T047: 외부 토큰과 권한 범위 밖의 일반 API 변경을 막는다.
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

        var issued = issueCourseSummaryToken();
        // 요약 조회에 발급한 토큰으로 일반 완료 API의 사용자 세션을 대체할 수 없다.
        mvc.perform(post("/api/tasks/" + id() + "/complete")
                        .header("Origin", ORIGIN)
                        .header("Authorization", "Bearer " + issued.token())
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
    // 현재 과정의 사업에만 접근하는 토큰을 관리자 API로 발급한다.
    private IssuedApiClientResponse issueCourseSummaryToken() throws Exception {
        var request = new IssueApiClientRequest(
                "공통 권한 검증", "COURSE_SUMMARY_READ", List.of(course.getBusiness().getId().toString())
        );
        var result = mvc.perform(post("/api/admin/api-clients").session(session(admin)).header("Origin", ORIGIN)
                        .contentType("application/json").content(mapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();
        return mapper.readValue(result.getResponse().getContentAsString(), IssuedApiClientResponse.class);
    }
}

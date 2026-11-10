package com.team1.portal.acceptance.custom.access;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.task.service.TaskContractPersistenceSupport;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CustomTaskPermissionsTest extends TaskContractPersistenceSupport {

    // T046: 실제 VIEWER/LEADER 화면 계정도 리더 역할을 얻지 않으며 확인 API는 403
    // 열람 전용 리더가 확인 API 호출 - 거부
    @Test
    void T046_viewerLeaderCannotReviewTaskThroughHttp() throws Exception {
        var done = postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), null));
        mvc.perform(post("/api/tasks/" + id() + "/review").session(session(viewer))
                        .header("Origin", ORIGIN).contentType("application/json")
                        .content(mapper.writeValueAsString(new ReviewTaskRequest(done.version(), UUID.randomUUID(), null))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        entityManager.clear();
        assertEquals("DONE", entityManager.find(Task.class, task.getId()).getStatus());
        assertEquals(1, logs().size());
    }

    // T050: 조직1 리더 + 영역2 리더는 조직2의 영역2 업무를 실제 확인하고 리더 역할로 기록
    // 조직 1 리더 + 영역 2 리더가 조직 2의 영역 2 할 일 확인 - 성공
    @Test
    void T050_combinedLeaderReviewsDesignatedAreaInAnotherOrganization() throws Exception {
        var otherOrg = persist(new OrgUnit("조직2 " + UUID.randomUUID(), 0, true, false));
        var business = entityManager.find(Business.class, course.getBusiness().getId());
        var otherCourse = persist(new Course(business, otherOrg, new CreateCourseRequest(
                business.getId().toString(), UUID.randomUUID().toString(), otherOrg.getId().toString(), "타 조직",
                course.getStartDate(), course.getEndDate(), null, List.of())));
        var template = persist(new TaskTemplate(business, entityManager.find(Area.class, auditArea.getId()),
                new CreateTemplateRequest(business.getId().toString(), auditArea.getId().toString(),
                        UUID.randomUUID().toString(), "영역2 확인", null, ReferenceType.COURSE_END,
                        1, null, null, null, null, null, true, 0, List.of(), List.of())));
        var target = persist(new Task(otherCourse, template, 0, null, 1,
                new BusinessDayCalculator().calculate(otherCourse.getEndDate(), 1, COMMON_HOLIDAYS)));
        entityManager.flush();
        var done = postTask(admin, target.getId().toString(), "complete",
                new CompleteTaskRequest(0L, UUID.randomUUID(), null));
        var combined = user(leader);
        assertEquals(Set.of(LeaderType.ORG_UNIT, LeaderType.AREA), combined.roles().stream()
                .map(AuthResponse.RoleInfo::leaderType).collect(java.util.stream.Collectors.toSet()));
        var result = postTask(leader, target.getId().toString(), "review",
                new ReviewTaskRequest(done.version(), UUID.randomUUID(), null));
        assertEquals("REVIEWED", result.status());
        assertEquals(leader.getId().toString(), result.reviewedBy().id());
        assertEquals(UserRoleType.LEADER, entityManager.find(TaskAction.class,
                Long.valueOf(result.reviewActionLogId())).getActorRole());
    }

    // 테스트가 만든 계정의 실제 DB 역할을 매 요청에서 다시 조회
    private AuthResponse.UserInfo user(User actor) {
        return authUsers.currentUser(actor.getId()).user();
    }
}

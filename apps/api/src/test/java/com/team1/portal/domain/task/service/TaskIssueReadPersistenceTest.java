package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.TaskIssueQuery;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class TaskIssueReadPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private TaskIssueReadService service;

    // 사업·상태·종류·과정 필터를 전체 건수에도 적용하고 보관·완료·해결 기록을 보존한다.
    @Test
    void filtersBeforeCountingAndPreservesCompletionAndStoredSnapshots() {
        var actor = new User(UUID.randomUUID() + "@example.com", "관리자", UserStatus.ACTIVE, null);
        em.persist(actor);
        var task = fixture(false);
        var other = fixture(true);
        var at = Instant.parse("2026-11-19T00:00:00Z");
        String details = "{\"before\":{\"title\":\"발견 당시 업무\"},\"expected\":[]}";
        var open = new TaskIssue(task, TaskIssue.Type.SCHEDULE_MISMATCH, details, at);
        var resolved = new TaskIssue(task, TaskIssue.Type.TEMPLATE_MISMATCH, details, at);
        ReflectionTestUtils.setField(resolved, "resolvedAt", at.plusSeconds(1));
        ReflectionTestUtils.setField(resolved, "resolvedBy", actor.getId());
        ReflectionTestUtils.setField(resolved, "resolutionNote", "기존 해결 메모");
        em.persist(open);
        em.persist(resolved);
        em.persist(new TaskIssue(other, details, at));
        task.getCourse().archive(at);
        em.flush();
        long version = task.getVersion();
        long taskId = task.getId();
        String businessId = task.getCourse().getBusiness().getId().toString();
        String courseId = task.getCourse().getId().toString();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(), UserStatus.ACTIVE, null,
                List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        em.clear();
        var defaults = service.list(admin, new TaskIssueQuery(businessId, null, null, null, null, null));
        assertEquals(1L, defaults.totalElements());
        assertEquals(open.getId().toString(), defaults.items().getFirst().id());
        var all = service.list(admin, new TaskIssueQuery(businessId, courseId, null, TaskIssueQuery.State.ALL, 0, 1));
        assertEquals(2L, all.totalElements());
        assertEquals(2, all.totalPages());
        assertEquals(resolved.getId().toString(), all.items().getFirst().id());
        var next = service.list(admin, new TaskIssueQuery(businessId, courseId, null, TaskIssueQuery.State.ALL, 1, 1));
        assertEquals(open.getId().toString(), next.items().getFirst().id());
        var filtered = service.list(admin, new TaskIssueQuery(businessId, courseId,
                TaskIssue.Type.TEMPLATE_MISMATCH, TaskIssueQuery.State.RESOLVED, 0, 20));
        assertEquals(1L, filtered.totalElements());
        assertEquals("기존 해결 메모", filtered.items().getFirst().resolutionNote());
        assertEquals(0L, service.list(admin, new TaskIssueQuery(businessId, other.getCourse().getId().toString(),
                null, TaskIssueQuery.State.ALL, 0, 20)).totalElements());
        var detail = service.detail(admin, open.getId().toString());
        assertEquals("발견 당시 업무", detail.details().path("before").path("title").asString());
        assertTrue(detail.details().path("expected").isEmpty());
        em.clear();
        var saved = em.find(Task.class, taskId);
        assertEquals("DONE", saved.getStatus());
        assertEquals(version, saved.getVersion());
        assertNull(em.find(TaskIssue.class, open.getId()).getResolvedAt());
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        assertEquals(mapper.readTree(details), mapper.readTree(em.find(TaskIssue.class, open.getId()).getDetails()));
    }

    // 리더·겸직·열람 전용의 범위를 목록 건수·페이지·상세 모두에 동일하게 적용한다.
    @ParameterizedTest
    @ValueSource(strings = {"ORG", "AREA", "BOTH", "VIEWER", "ADMIN"})
    void matchesLeaderScopeAcrossCountsPagesAndDetails(String kind) {
        String key = UUID.randomUUID().toString();
        var business = new Business(key, 0, true);
        var own = new OrgUnit("소속 " + key, 0, true, false);
        var other = new OrgUnit("다른 " + key, 1, true, false);
        var closed = new OrgUnit("폐쇄 " + key, 2, true, true);
        var area = new Area("a-" + key, "영역1 " + key, 0, true, false);
        var another = new Area("b-" + key, "영역2 " + key, 1, true, false);
        for (var entity : List.of(business, own, other, closed, area, another)) {
            em.persist(entity);
        }
        var targets = List.of(fixture(business, own, area), fixture(business, own, another),
                fixture(business, other, area), fixture(business, other, another),
                fixture(business, closed, another), fixture(business, own, area));
        var at = Instant.parse("2026-11-19T00:00:00Z");
        targets.getLast().getCourse().archive(at);
        var rows = targets.stream().map(task -> new TaskIssue(task,
                "{\"before\":{},\"expected\":[]}", at)).toList();
        rows.forEach(em::persist);
        em.flush();
        var ownInfo = new AuthResponse.OrgUnitInfo(own.getId().toString(), own.getName());
        var otherInfo = new AuthResponse.OrgUnitInfo(other.getId().toString(), other.getName());
        var areaInfo = new AuthResponse.AreaInfo(area.getId().toString(), area.getName(), false);
        List<AuthResponse.RoleInfo> roles = switch (kind) {
            case "ORG" -> List.of(new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                    LeaderType.ORG_UNIT, null, ownInfo));
            case "AREA" -> List.of(new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                    LeaderType.AREA, null, ownInfo, areaInfo));
            case "BOTH" -> List.of(new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                    LeaderType.ORG_UNIT, null, otherInfo), new AuthResponse.RoleInfo(UserRoleType.LEADER,
                    RoleScopeType.ORG_UNIT, LeaderType.AREA, null, ownInfo, areaInfo));
            case "VIEWER" -> List.of(new AuthResponse.RoleInfo(UserRoleType.VIEWER, RoleScopeType.ORG_UNIT,
                    null, ViewerTargetRole.LEADER, ownInfo));
            default -> List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        };
        var user = new AuthResponse.UserInfo("1", "leader@example.com", "조회 사용자", UserStatus.ACTIVE,
                ownInfo, List.of(), roles);
        List<Integer> allowed = switch (kind) {
            case "ORG" -> List.of(0, 1, 4);
            case "AREA" -> List.of(0, 1, 2, 4);
            case "VIEWER" -> List.of(0, 1);
            default -> List.of(0, 1, 2, 3, 4);
        };
        String businessId = business.getId().toString();
        var page = service.visibleList(user, new TaskIssueQuery(businessId, null, null, null, 0, 1));
        assertEquals(allowed.size(), page.totalElements());
        assertEquals(allowed.size(), page.totalPages());
        var all = service.visibleList(user, new TaskIssueQuery(businessId, null, null, null, 0, 100));
        assertEquals(allowed.size(), all.items().stream().map(value -> value.id()).distinct().count());
        for (int index = 0; index < rows.size(); index++) {
            String id = rows.get(index).getId().toString();
            if (allowed.contains(index)) {
                assertEquals(id, service.visibleDetail(user, id).issue().id());
            } else {
                assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(BusinessException.class,
                        () -> service.visibleDetail(user, id)).getErrorCode());
            }
        }
    }

    // 독립된 사업·과정·완료 업무를 준비하고 기존 참조 구조를 그대로 사용한다.
    private Task fixture(boolean active) {
        String key = UUID.randomUUID().toString();
        var business = new Business("불일치 " + key, 0, active);
        var area = new Area("issue-" + key, "불일치 " + key, 0, true, false);
        var org = new OrgUnit("불일치 " + key, 0, true, false);
        em.persist(business);
        em.persist(area);
        em.persist(org);
        return fixture(business, org, area);
    }

    // 지정한 사업·조직·영역에 독립 완료 업무를 준비한다.
    private Task fixture(Business business, OrgUnit org, Area area) {
        String key = UUID.randomUUID().toString();
        var course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), key,
                org.getId().toString(), key, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31), null, List.of()));
        em.persist(course);
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(business.getId().toString(),
                area.getId().toString(), key, "완료 업무", null, ReferenceType.COURSE_START, 0,
                null, null, null, null, null, false, 0, List.of(), List.of()));
        em.persist(template);
        var task = new Task(course, template, 0, null, 0,
                new BusinessDayCalculator().calculate(course.getStartDate(), 0, Set.of()));
        task.complete();
        em.persist(task);
        return task;
    }
}

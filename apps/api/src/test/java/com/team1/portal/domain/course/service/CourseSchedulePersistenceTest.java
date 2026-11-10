package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CorrectCourseEndDateRequest;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.dto.UpdateCourseScheduleRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskGenerationService;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CourseSchedulePersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private CourseScheduleService service;

    @Autowired
    private TaskGenerationService generation;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private Clock clock;

    private Business business;
    private OrgUnit org;
    private Area area;
    private User actor;
    private Course course;
    private LocalDate today;

    // 현재 날짜에 상대적인 독립 사업·과정을 만들고 시험이 끝나면 모두 롤백
    @BeforeEach
    void setUp() {
        today = LocalDate.now(clock);
        String key = UUID.randomUUID().toString();
        business = new Business("일정 시험 " + key, 0, true);
        org = new OrgUnit("일정 조직 " + key, 0, true, false);
        area = new Area("schedule-" + key, "일정 영역 " + key, 0, true, false);
        actor = new User(key + "@example.com", "일정 관리자", UserStatus.ACTIVE, org);
        em.persist(business);
        em.persist(org);
        em.persist(area);
        em.persist(actor);
        em.flush();
        em.persist(new TaskTemplate(business, area, new CreateTemplateRequest(business.getId().toString(),
                area.getId().toString(), "MONTH", "월 업무", "운영", ReferenceType.MONTH_END,
                0, null, null, null, null, null, true, 0, List.of(), List.of())));
        course = course(today.minusDays(10), today.plusDays(50));
    }

    // 실제 일정 변경·재계산·감사를 저장하고 재조회하며 동일 요청값은 버전·이력 증가 없이 반환
    @Test
    void updatesScheduleTasksAndHistoryTogether() {
        var user = user(UserRoleType.ADMIN);
        var beforeEnd = course.getEndDate();
        var end = beforeEnd.plusDays(30);
        var result = service.update(user, course.getId().toString(), request(end, 0));
        em.clear();
        var saved = em.find(Course.class, course.getId());
        assertEquals(1, saved.getVersion());
        assertEquals(2, saved.getScheduleRevision());
        assertEquals(end, saved.getEndDate());
        assertEquals(1, result.course().version());
        assertTrue(result.recalculation().createdTaskCount() > 0);
        assertTrue(tasks.findAllLockedByCourseId(saved.getId()).stream().allMatch(task -> task.getScheduleRevision() == 2));
        var history = service.changes(user, saved.getId().toString(), 0, 20);
        assertEquals(1, history.totalElements());
        assertEquals(beforeEnd, history.items().getFirst().before().endDate());
        assertEquals(end, history.items().getFirst().after().endDate());
        assertEquals(UserRoleType.ADMIN, history.items().getFirst().actor().role());
        var repeated = service.update(user, saved.getId().toString(), request(end, 1));
        assertEquals(0, repeated.recalculation().updatedTaskCount());
        assertEquals(0, repeated.recalculation().createdTaskCount());
        assertEquals(1, repeated.course().version());
        assertEquals(1, service.changes(user, saved.getId().toString(), 0, 20).totalElements());
    }

    // T010: 시작일을 앞당기면 미완료만 새 기준으로 재구성하고 완료 원형과 변경 이력 한 건 보존
    // 과정 시작일을 앞당김 - 미완료 할 일만 새 기준으로 재계산, 완료 건 유지, 변경 이력 저장
    @Test
    void T010_earlierStartRecalculatesTodoAndPreservesCompletion() {
        var original = tasks.findAllLockedByCourseId(course.getId());
        var completed = original.getFirst();
        completed.complete();
        em.flush();
        var version = completed.getVersion();
        var deadline = completed.getDeadlineAdjustment();
        var start = course.getStartDate().minusDays(5);
        var request = new UpdateCourseScheduleRequest();
        request.setVersion(0L);
        request.setStartDate(start.toString());
        var result = service.update(user(UserRoleType.ADMIN), course.getId().toString(), request);
        em.clear();
        var done = em.find(com.team1.portal.domain.task.entity.Task.class, completed.getId());
        assertEquals(version, done.getVersion());
        assertEquals(deadline, done.getDeadlineAdjustment());
        assertEquals("DONE", done.getStatus());
        assertEquals(start, em.find(Course.class, course.getId()).getStartDate());
        assertTrue(result.recalculation().createdTaskCount() > 0);
        assertTrue(tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(task -> "TODO".equals(task.getStatus())).allMatch(task -> task.getScheduleRevision() == 2));
        assertEquals(1, service.changes(user(UserRoleType.ADMIN), course.getId().toString(), 0, 20).totalElements());
    }

    // 종료일 관리자 정정은 사유·전후 값·역할을 보존하고 현재 이름으로 이력을 조회
    @Test
    void correctsEndedCourseWithAuditableReason() {
        var ended = course(today.minusDays(80), today.minusDays(1));
        var user = user(UserRoleType.ADMIN);
        String id = ended.getId().toString();
        assertTrue(service.context(user, id).permissions().canCorrectEndDate());
        var result = service.correctEndDate(user, id,
                new CorrectCourseEndDateRequest(0L, today.plusDays(30).toString(), "  종료일 오입력  "));
        actor.applySeedData("변경된 현재 이름", UserStatus.ACTIVE, org);
        em.flush();
        em.clear();
        var history = service.changes(user, id, 0, 20).items().getFirst();
        assertFalse(result.course().isReadOnly());
        assertTrue(result.permissions().canEditSchedule());
        assertEquals("종료일 오입력", history.reason());
        assertEquals("END_DATE_CORRECTION", history.source().name());
        assertEquals(today.minusDays(1), history.before().endDate());
        assertEquals(today.plusDays(30), history.after().endDate());
        assertEquals("변경된 현재 이름", history.actor().name());
        assertEquals(UserRoleType.ADMIN, history.actor().role());
    }

    // 실제 배정으로 수정한 담당자의 당시 역할을 보존하며 배정 해제 뒤에는 이력 조회도 거부
    @Test
    void checksCurrentDatabaseAssignmentForEditAndHistory() {
        var assignment = new CourseAssignee(course, area, actor);
        em.persist(assignment);
        em.flush();
        var user = user(UserRoleType.ASSIGNEE);
        String id = course.getId().toString();
        service.update(user, id, request(course.getEndDate().plusDays(1), 0));
        assertEquals(UserRoleType.ASSIGNEE, service.changes(user, id, 0, 20).items().getFirst().actor().role());
        em.remove(assignment);
        em.flush();
        assertThrows(BusinessException.class, () -> service.changes(user, id, 0, 20));
    }

    // 독립된 기간의 과정과 템플릿 업무 준비
    private Course course(LocalDate start, LocalDate end) {
        var value = new Course(business, org, new CreateCourseRequest(business.getId().toString(),
                "schedule-" + UUID.randomUUID(), org.getId().toString(), "일정 과정", start, end, null, List.of()));
        em.persist(value);
        em.flush();
        generation.generate(value);
        return value;
    }

    // 현재 시험 사용자의 역할 범위를 인증 응답으로 구성
    private AuthResponse.UserInfo user(UserRoleType role) {
        var orgInfo = new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
        return new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(), UserStatus.ACTIVE,
                orgInfo, List.of(), List.of(new AuthResponse.RoleInfo(role,
                role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                null, null, role == UserRoleType.ADMIN ? null : orgInfo)));
    }

    // 종료일만 지정한 유효한 일반 변경 요청 준비
    private UpdateCourseScheduleRequest request(LocalDate end, long version) {
        var request = new UpdateCourseScheduleRequest();
        request.setVersion(version);
        request.setEndDate(end.toString());
        return request;
    }
}

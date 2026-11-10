package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.*;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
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
class CourseAssignmentWritePersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private CourseAssignmentService service;

    @Autowired
    private TaskGenerationService generation;

    @Autowired
    private CourseAssigneeRepository assignments;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private Clock clock;

    private Business business;
    private OrgUnit org;
    private Area area;
    private Course course;
    private User admin;
    private User leader;
    private User active;
    private User inactive;
    private User replacement;
    private CourseAssignee kept;

    // 독립된 후보·역할·영역·과정을 만들고 시험 종료 시 모든 데이터를 롤백
    @BeforeEach
    void setUp() {
        String key = UUID.randomUUID().toString();
        business = new Business("배정 교체 " + key, 0, true);
        org = new OrgUnit("배정 교체 조직 " + key, 0, true, false);
        area = new Area("replace-" + key, "배정 교체 영역 " + key, 0, true, false);
        em.persist(business);
        em.persist(org);
        em.persist(area);
        em.flush();
        admin = person("관리자", UserStatus.ACTIVE);
        leader = person("리더", UserStatus.ACTIVE);
        em.persist(new UserRole(admin, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        em.persist(new UserRole(leader, UserRoleType.LEADER, RoleScopeType.ORG_UNIT, org, LeaderType.ORG_UNIT, null));
        active = assignee("정상 담당", UserStatus.ACTIVE);
        inactive = assignee("비활성 담당", UserStatus.INACTIVE);
        replacement = assignee("교체 담당", UserStatus.ACTIVE);
        em.persist(template("START", ReferenceType.COURSE_START));
        em.persist(template("END", ReferenceType.COURSE_END));
        em.persist(template("ALWAYS", ReferenceType.ALWAYS));
        LocalDate today = LocalDate.now(clock);
        course = course(today, today.plusDays(30));
        kept = new CourseAssignee(course, area, active);
        em.persist(kept);
        em.persist(new CourseAssignee(course, area, inactive));
        em.flush();
    }

    // 유지할 행·업무 스냅샷은 바꾸지 않고 부모 버전·감사만 증가
    @Test
    void changesAssignmentsAndParentVersionWithoutChangingTasks() {
        var original = tasks.findAllLockedByCourseId(course.getId());
        var done = original.stream().filter(task -> task.getReferenceTypeSnapshot() == ReferenceType.COURSE_END)
                .findFirst().orElseThrow();
        done.complete();
        em.flush();
        var versions = original.stream().map(Task::getVersion).toList();
        var deadlines = original.stream().map(Task::getDeadlineAdjustment).toList();
        long keptId = kept.getId();
        // JVM과 PostgreSQL의 시각 정밀도 차이를 제외하고 실제 저장된 생성 시각의 보존을 검증
        em.refresh(kept);
        var keptTime = kept.getCreatedAt();
        var result = service.replace(user(UserRoleType.ADMIN), course.getId().toString(), request(active, replacement));
        em.clear();

        assertEquals(1, result.course().version());
        assertEquals(1, em.find(Course.class, course.getId()).getVersion());
        assertEquals(1, result.assignmentChange().changedAreaCount());
        assertEquals(2, result.assignmentChange().assignmentChangedTaskCount());
        assertEquals(keptTime, em.find(CourseAssignee.class, keptId).getCreatedAt());
        var current = tasks.findAllLockedByCourseId(course.getId());
        assertEquals(versions, current.stream().map(Task::getVersion).toList());
        assertEquals(deadlines, current.stream().map(Task::getDeadlineAdjustment).toList());
        assertEquals("DONE", em.find(Task.class, done.getId()).getStatus());
        assertEquals(1, em.find(Course.class, course.getId()).getScheduleRevision());
        assertEquals(1, auditCount("COURSE_ASSIGNMENTS_UPDATE", course));
    }

    // 같은 트랜잭션에서 연속으로 실제 배정을 바꿔도 기존 잠금 수준과 무관하게 매번 버전 증가
    @Test
    void incrementsVersionForEachActualReplacementInSameTransaction() {
        var first = service.replace(user(UserRoleType.ADMIN), course.getId().toString(), request(active, replacement));
        var next = new ReplaceCourseAssigneesRequest(first.course().version(),
                List.of(new CourseAssignees(area.getId().toString(), List.of(active.getId().toString()))));
        var second = service.replace(user(UserRoleType.ADMIN), course.getId().toString(), next);
        em.clear();
        assertEquals(2, second.course().version());
        assertEquals(2, em.find(Course.class, course.getId()).getVersion());
        assertEquals(2, auditCount("COURSE_ASSIGNMENTS_UPDATE", course));
    }

    // 리더의 같은 집합 재입력은 버전·감사를 늘리지 않으며 오래된 버전은 거부
    @Test
    void leaderReplacementAndNoOpKeepSingleVersionIncrement() {
        String id = course.getId().toString();
        var first = service.replace(user(UserRoleType.LEADER), id, request(active, replacement));
        assertEquals(1, first.course().version());
        var repeated = new ReplaceCourseAssigneesRequest(1L, List.of(new CourseAssignees(area.getId().toString(),
                List.of(replacement.getId().toString(), active.getId().toString()))));
        assertEquals(0, service.replace(user(UserRoleType.LEADER), id, repeated).assignmentChange().changedAreaCount());
        em.clear();
        assertEquals(1, em.find(Course.class, course.getId()).getVersion());
        assertEquals(1, auditCount("COURSE_ASSIGNMENTS_UPDATE", course));
        assertThrows(BusinessException.class, () -> service.replace(user(UserRoleType.LEADER), id, request(active, replacement)));
    }

    // 종료 과정 예외도 마감·종료일을 바꾸지 않고 필수 사유 기록
    @Test
    void replacesEndedAssignmentsWithoutChangingEndDate() {
        LocalDate today = LocalDate.now(clock);
        var ended = course(today.minusDays(60), today.minusDays(1));
        em.persist(new CourseAssignee(ended, area, inactive));
        em.flush();
        var result = service.replaceEnded(user(UserRoleType.ADMIN), ended.getId().toString(),
                new ReplaceEndedCourseAssigneesRequest(0L, List.of(new CourseAssignees(area.getId().toString(),
                        List.of(replacement.getId().toString()))), "교체 사유"));
        em.clear();
        assertTrue(result.course().isReadOnly());
        assertEquals(1, result.course().version());
        assertEquals(today.minusDays(1), em.find(Course.class, ended.getId()).getEndDate());
        assertEquals(1, auditCount("COURSE_ENDED_ASSIGNMENTS_UPDATE", ended));
    }

    // 현재 배정이 아닌 비활성 사용자는 새 후보로 지정할 수 없으며 기존 행 유지
    @Test
    void rejectsInactiveNewCandidateBeforeAnyMutation() {
        var otherInactive = assignee("새 비활성 담당", UserStatus.INACTIVE);
        em.flush();
        assertThrows(BusinessException.class,
                () -> service.replace(user(UserRoleType.ADMIN), course.getId().toString(), request(active, otherInactive)));
        assertEquals(0, course.getVersion());
        assertEquals(2, assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(course.getId())).size());
        assertEquals(0, auditCount("COURSE_ASSIGNMENTS_UPDATE", course));
    }

    // 역할 조건을 갖춘 같은 조직·영역의 후보 저장
    private User assignee(String name, UserStatus status) {
        var user = person(name, status);
        em.persist(new UserRole(user, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, org, null, null));
        em.persist(new UserArea(user, area));
        return user;
    }

    // 독립된 사용자 저장
    private User person(String name, UserStatus status) {
        var user = new User(UUID.randomUUID() + "@example.com", name, status, org);
        em.persist(user);
        return user;
    }

    // 기간을 지정한 과정과 현재 템플릿 업무 생성
    private Course course(LocalDate start, LocalDate end) {
        var value = new Course(business, org, new CreateCourseRequest(business.getId().toString(),
                "replace-" + UUID.randomUUID(), org.getId().toString(), "교체 과정", start, end, null, List.of()));
        em.persist(value);
        em.flush();
        generation.generate(value);
        return value;
    }

    // 일반·상시 업무의 템플릿 준비
    private TaskTemplate template(String key, ReferenceType type) {
        return new TaskTemplate(business, area, new CreateTemplateRequest(business.getId().toString(),
                area.getId().toString(), key, "배정 업무", "운영", type, type == ReferenceType.ALWAYS ? null : 0,
                null, null, null, null, null, false, 0, List.of(), List.of()));
    }

    // 현재 인증 응답을 실제 저장 역할과 대응
    private AuthResponse.UserInfo user(UserRoleType role) {
        var actor = role == UserRoleType.ADMIN ? admin : leader;
        var orgInfo = new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
        return new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(), UserStatus.ACTIVE,
                orgInfo, List.of(), List.of(new AuthResponse.RoleInfo(role,
                role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                role == UserRoleType.LEADER ? LeaderType.ORG_UNIT : null, null,
                role == UserRoleType.ADMIN ? null : orgInfo)));
    }

    // 한 영역의 전체 공동 담당 목록 지정
    private ReplaceCourseAssigneesRequest request(User... people) {
        return new ReplaceCourseAssigneesRequest(0L, List.of(new CourseAssignees(area.getId().toString(),
                java.util.Arrays.stream(people).map(user -> user.getId().toString()).toList())));
    }

    // 다른 과정 감사를 제외하고 처리 종류별 건수 조회
    private long auditCount(String action, Course course) {
        return em.createQuery("select count(a) from AuditLog a where a.targetType = 'COURSE' "
                        + "and a.targetId = :id and a.action = :action", Long.class)
                .setParameter("id", course.getId()).setParameter("action", action).getSingleResult();
    }
}

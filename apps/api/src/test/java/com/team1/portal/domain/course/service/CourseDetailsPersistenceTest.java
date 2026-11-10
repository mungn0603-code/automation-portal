package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.dto.UpdateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskGenerationService;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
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
class CourseDetailsPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private CourseService service;

    @Autowired
    private CourseScheduleService schedules;

    @Autowired
    private TaskGenerationService generation;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private Clock clock;

    private Course course;
    private AuthResponse.UserInfo admin;

    // 독립된 과정·종료 기준 업무만 준비하고 전체 데이터를 시험 트랜잭션에서 롤백
    @BeforeEach
    void setUp() {
        String key = UUID.randomUUID().toString();
        var business = new Business("정보 수정 " + key, 0, true);
        var org = new OrgUnit("정보 수정 조직 " + key, 0, true, false);
        var area = new Area("details-" + key, "정보 수정 영역 " + key, 0, true, false);
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, org);
        em.persist(business);
        em.persist(org);
        em.persist(area);
        em.persist(actor);
        em.flush();
        em.persist(new TaskTemplate(business, area, new CreateTemplateRequest(business.getId().toString(),
                area.getId().toString(), "END", "종료 업무", "운영", ReferenceType.COURSE_END,
                0, null, null, null, null, null, false, 0, List.of(), List.of())));
        LocalDate today = LocalDate.now(clock);
        course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), "details-" + key,
                org.getId().toString(), "기존 이름", today, today.plusDays(30), 30, List.of()));
        em.persist(course);
        em.flush();
        generation.generate(course);
        admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(), UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }

    // 이름·정원 변경은 과정 version만 올리고 업무 version·마감·일정 개정은 그대로 유지
    @Test
    void persistsDetailsWithoutChangingTasksOrScheduleHistory() {
        var task = tasks.findAllLockedByCourseId(course.getId()).getFirst();
        long taskVersion = task.getVersion();
        var deadline = task.getDeadlineAdjustment();
        var start = course.getStartDate();
        var end = course.getEndDate();
        var request = request(0);
        request.setName("바뀐 이름");
        request.setCapacity(null);
        var result = service.update(admin, course.getId().toString(), request);
        em.clear();
        var saved = em.find(Course.class, course.getId());
        var savedTask = em.find(com.team1.portal.domain.task.entity.Task.class, task.getId());

        assertEquals("바뀐 이름", saved.getName());
        assertNull(saved.getCapacity());
        assertEquals(1, saved.getVersion());
        assertEquals(1, result.course().version());
        assertEquals(1, saved.getScheduleRevision());
        assertEquals(start, saved.getStartDate());
        assertEquals(end, saved.getEndDate());
        assertEquals(taskVersion, savedTask.getVersion());
        assertEquals(deadline, savedTask.getDeadlineAdjustment());
        assertEquals(1, auditCount());
        assertEquals(0, schedules.changes(admin, saved.getId().toString(), 0, 20).totalElements());
    }

    // 현재 값 재입력은 실제 DB에서도 과정 version·감사 이력을 추가하지 않음
    @Test
    void identicalDetailsDoNotIncrementVersionOrAuditCount() {
        var request = request(0);
        request.setName("기존 이름");
        request.setCapacity(30);
        assertEquals(0, service.update(admin, course.getId().toString(), request).course().version());
        em.flush();
        em.clear();
        assertEquals(0, em.find(Course.class, course.getId()).getVersion());
        assertEquals(0, auditCount());
    }

    // 다른 과정의 기록을 제외하고 현재 과정의 정보 수정 감사 건수만 조회
    private long auditCount() {
        return em.createQuery("select count(a) from AuditLog a where a.targetType = 'COURSE' "
                        + "and a.targetId = :id and a.action = 'COURSE_UPDATE'", Long.class)
                .setParameter("id", course.getId()).getSingleResult();
    }

    // 검증할 현재 과정 버전 요청 준비
    private UpdateCourseRequest request(long version) {
        var request = new UpdateCourseRequest();
        request.setVersion(version);
        return request;
    }
}

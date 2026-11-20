package com.team1.portal.domain.calendar;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.calendar.service.HolidayManagementService;
import com.team1.portal.domain.calendar.service.SpecialDaySyncService;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;


@SpringBootTest
@Transactional
public abstract class HolidayPersistenceSupport {
    protected static final LocalDate RAW_DATE = LocalDate.of(2096, 11, 21);

    @Autowired
    protected EntityManager em;

    @Autowired
    protected HolidayManagementService holidays;

    @Autowired
    protected SpecialDaySyncService sync;

    private Business business;
    private OrgUnit org;
    private Area area;
    protected Course course;
    protected AuthResponse.UserInfo admin;

    // DB의 기존 시연 데이터와 겹치지 않는 사업, 과정 및 감사 요청자를 준비한다.
    @BeforeEach
    protected void setUp() {
        String key = UUID.randomUUID().toString();
        business = new Business("휴일 " + key, 0, true);
        org = new OrgUnit("휴일 조직 " + key, 0, true, false);
        area = new Area("holiday-" + key, "휴일 영역 " + key, 0, true, false);
        var user = new User(key + "@example.com", "휴일 테스트 관리자", UserStatus.ACTIVE, null);
        em.persist(business);
        em.persist(org);
        em.persist(area);
        em.persist(user);
        course = persistCourse("holiday-" + key);
        admin = new AuthResponse.UserInfo(
                user.getId().toString(), user.getEmail(), user.getName(), UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );
    }

    // 마감 기준일이 검증 날짜와 같은 독립 과정을 저장한다.
    protected Course persistCourse(String key) {
        var result = new Course(business, org, new CreateCourseRequest(
                business.getId().toString(), key, org.getId().toString(),
                "휴일 검증 과정", RAW_DATE, RAW_DATE.plusDays(7), null, List.of()
        ));
        em.persist(result);
        return result;
    }

    // 마감이 아직 보정되지 않은 시작 기준 업무를 저장한다.
    protected Task persistTask(Course target, String templateKey) {
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), templateKey,
                "휴일 검증 업무", "운영", ReferenceType.COURSE_START, 0, null, null, null,
                null, null, true, 0, List.of(), List.of()
        ));
        em.persist(template);
        var deadline = new BusinessDayCalculator().calculate(RAW_DATE, 0, Set.of());
        var task = new Task(target, template, 0, null, 0, deadline);
        em.persist(task);
        return task;
    }

    // 영속성 컨텍스트를 비워 보정 결과를 DB에서 다시 읽는다.
    protected Task reload(Task task) {
        em.flush();
        em.clear();
        return em.find(Task.class, task.getId());
    }
}

package com.team1.portal.global.seed;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Service
@Profile("development-seed")
@RequiredArgsConstructor
public class PerformanceSeedService {
    private static final String BUSINESS_NAME = "성능 검증 시드";
    private static final int COURSE_COUNT = 300;
    private static final int TASK_COUNT = 20_000;

    private final BusinessRepository businesses;
    private final HolidayRepository holidays;
    private final TemplateManagementLock lock;
    private final EntityManager em;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    // 한 트랜잭션에서 성능 검증용 사업과 과정·업무만 생성하고 재실행 시 중복을 방지한다.
    @Transactional
    public Result apply() {
        lock.forChange();
        return businesses.findByName(BUSINESS_NAME)
                .map(business -> verify(business.getId(), false))
                .orElseGet(this::createDataset);
    }

    // 사업·조직·영역과 시험 로그인에 사용할 세 역할을 준비한다.
    private Result createDataset() {
        var business = persist(new Business(BUSINESS_NAME, 0, true));
        var org = persist(new OrgUnit("성능 검증 조직", 0, true, false));
        var area = persist(new Area("perf-seed", "성능 검증 영역", 0, true, false));
        var assignee = persist(new User("perf-assignee@example.com", "성능 담당자", UserStatus.ACTIVE, org));
        var leader = persist(new User("perf-leader@example.com", "성능 리더", UserStatus.ACTIVE, org));
        var admin = persist(new User("perf-admin@example.com", "성능 관리자", UserStatus.ACTIVE, null));
        persist(new UserArea(assignee, area));
        persist(new UserRole(assignee, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, org, null, null));
        persist(new UserRole(leader, UserRoleType.LEADER, RoleScopeType.ORG_UNIT, org, LeaderType.ORG_UNIT, null));
        persist(new UserRole(admin, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));

        long businessId = business.getId();
        long orgId = org.getId();
        long assigneeId = assignee.getId();
        long areaId = area.getId();
        int baseTasks = TASK_COUNT / COURSE_COUNT;
        int extraCourses = TASK_COUNT % COURSE_COUNT;
        var templateIds = new ArrayList<Long>(baseTasks + 1);
        for (int index = 0; index <= baseTasks; index++) {
            var template = persist(new TaskTemplate(business, area, new CreateTemplateRequest(
                    Long.toString(businessId), Long.toString(areaId), "perf-" + index,
                    "성능 업무 " + index, "운영", ReferenceType.COURSE_START, index, null, null,
                    null, null, null, true, index, List.of(), List.of()
            )));
            templateIds.add(template.getId());
        }

        var today = LocalDate.now(clock);
        var holidayDates = holidays.findHolidayDates();
        var calculator = new BusinessDayCalculator();
        for (int index = 0; index < COURSE_COUNT; index++) {
            var start = today.minusDays(index % 90);
            var input = new CreateCourseRequest(
                    Long.toString(businessId), "perf-course-" + index, Long.toString(orgId),
                    "성능 과정 " + index, start, start.plusDays(89), null, List.of()
            );
            var target = persist(new Course(
                    em.getReference(Business.class, businessId), em.getReference(OrgUnit.class, orgId), input
            ));
            persist(new CourseAssignee(target, em.getReference(Area.class, areaId),
                    em.getReference(User.class, assigneeId)));
            int count = index < extraCourses ? baseTasks + 1 : baseTasks;
            for (int offset = 0; offset < count; offset++) {
                var template = em.getReference(TaskTemplate.class, templateIds.get(offset));
                persist(new Task(target, template, 0, null, offset, calculator.calculate(start, offset, holidayDates)));
            }
            em.flush();
            // 과정마다 영속성 컨텍스트를 비우되 전체 생성은 한 트랜잭션으로 유지한다.
            em.clear();
        }
        return verify(businessId, true);
    }

    // 정확한 데이터 규모를 확인하고 기존 시드가 바뀐 경우 그 상태에서 실행을 중단한다.
    private Result verify(long businessId, boolean created) {
        int courses = jdbc.queryForObject("SELECT count(*) FROM courses WHERE business_id = ?", Integer.class, businessId);
        int tasks = jdbc.queryForObject("SELECT count(*) FROM tasks WHERE business_id = ?", Integer.class, businessId);
        if (courses != COURSE_COUNT || tasks != TASK_COUNT) {
            throw new IllegalStateException("성능 시드 사업의 과정·업무 건수가 예상과 다릅니다.");
        }
        return new Result(businessId, courses, tasks, created);
    }

    // 연관 엔티티를 연결할 수 있게 저장한 엔티티를 반환한다.
    private <T> T persist(T entity) {
        em.persist(entity);
        return entity;
    }

    public record Result(
            long businessId, // 성능 API 요청에 사용할 사업 ID
            int courses, // 저장된 과정 수
            int tasks, // 저장된 업무 수
            boolean created // 이번 호출에서 신규 생성했는지 여부
    ) {
    }
}

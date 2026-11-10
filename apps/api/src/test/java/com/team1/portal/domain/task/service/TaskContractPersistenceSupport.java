package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "portal.auth.allowed-origins=http://localhost:5173")
@Transactional
public abstract class TaskContractPersistenceSupport {

    // 엑셀 공통 세트에 명시된 휴일만 사용해 개발 DB의 추가 휴일과 분리
    protected static final Set<LocalDate> COMMON_HOLIDAYS = Set.of(
            LocalDate.of(2026, 10, 3), LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 9),
            LocalDate.of(2026, 12, 25), LocalDate.of(2027, 1, 1));
    protected static final Instant FIXED_TIME = Instant.parse("2027-04-01T00:00:00Z");
    protected static final String ORIGIN = "http://localhost:5173";

    @Autowired
    protected EntityManager entityManager;

    @Autowired
    protected WebApplicationContext webContext;

    @Autowired
    protected AuthUserService authUsers;

    @Autowired
    protected ObjectMapper mapper;

    @MockitoBean
    protected Clock clock;

    @MockitoBean
    protected HolidayRepository holidays;

    protected OrgUnit ownOrg;
    protected Area ownArea;
    protected Area auditArea;
    protected Course course;
    protected Task task;
    protected User first;
    protected User second;
    protected User leader;
    protected User admin;
    protected User viewer;
    protected MockMvc mvc;

    // 실제 계정·역할·공동 배정과 종료일+1 업무를 저장하고 HTTP에는 실제 서비스 사용
    @BeforeEach
    protected void setUp() {
        when(clock.instant()).thenReturn(FIXED_TIME);
        when(clock.withZone(any(ZoneId.class))).thenAnswer(invocation ->
                Clock.fixed(clock.instant(), invocation.getArgument(0, ZoneId.class)));
        when(holidays.findHolidayDates()).thenReturn(COMMON_HOLIDAYS);
        String key = UUID.randomUUID().toString();
        var business = persist(new Business("공통 사례 " + key, 0, true));
        ownOrg = persist(new OrgUnit("조직1 " + key, 0, true, false));
        ownArea = persist(new Area("K1-" + key, "담당 영역 " + key, 0, true, false));
        auditArea = persist(new Area("K2-" + key, "감사 영역 " + key, 1, true, false));
        first = account("first-" + key, "담당자1");
        second = account("second-" + key, "담당자2");
        leader = account("leader-" + key, "복수 리더");
        admin = account("admin-" + key, "관리자");
        viewer = account("viewer-" + key, "열람 전용 리더");
        for (var actor : List.of(first, second)) {
            persist(new UserArea(actor, ownArea));
            persist(new UserRole(actor, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, ownOrg, null, null));
        }
        persist(new UserRole(leader, UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                ownOrg, LeaderType.ORG_UNIT, null));
        persist(new UserRole(leader, UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                ownOrg, LeaderType.AREA, null, auditArea));
        persist(new UserRole(admin, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        persist(new UserRole(viewer, UserRoleType.VIEWER, RoleScopeType.ORG_UNIT,
                ownOrg, null, ViewerTargetRole.LEADER));
        course = persist(new Course(business, ownOrg, new CreateCourseRequest(
                business.getId().toString(), key, ownOrg.getId().toString(), "공통 사례 과정",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 24), null, List.of())));
        var template = persist(new TaskTemplate(business, ownArea, new CreateTemplateRequest(
                business.getId().toString(), ownArea.getId().toString(), key, "종료일+1", null,
                ReferenceType.COURSE_END, 1, null, null, null, null, null, true, 0, List.of(), List.of())));
        task = persist(new Task(course, template, 0, null, 1,
                new BusinessDayCalculator().calculate(course.getEndDate(), 1, COMMON_HOLIDAYS)));
        persist(new CourseAssignee(course, ownArea, first));
        persist(new CourseAssignee(course, ownArea, second));
        entityManager.flush();
        entityManager.clear();
        mvc = MockMvcBuilders.webAppContextSetup(webContext).build();
    }

    // 공통 C01 조건의 두 번째 업무는 별도 템플릿으로 만들어 중복 발생분 제약을 지킴
    protected Task additionalEndTask() {
        var current = entityManager.find(Course.class, course.getId());
        var template = persist(new TaskTemplate(current.getBusiness(), ownArea, new CreateTemplateRequest(
                current.getBusiness().getId().toString(), ownArea.getId().toString(), UUID.randomUUID().toString(),
                "두 번째 종료일+1", null, ReferenceType.COURSE_END, 1, null, null,
                null, null, null, true, 1, List.of(), List.of())));
        var value = persist(new Task(current, template, 0, null, 1,
                new BusinessDayCalculator().calculate(current.getEndDate(), 1, COMMON_HOLIDAYS)));
        entityManager.flush();
        return value;
    }

    // 실제 인증·컨트롤러·서비스를 거쳐 상태 변경 API의 응답 반환
    protected TaskResponse.TaskInfo postTask(
            User actor, // 요청할 실제 계정
            String taskId, // 변경할 업무 ID
            String action, // 완료·확인·취소 경로
            Object request // 해당 API의 요청 본문
    ) throws Exception {
        var result = mvc.perform(post("/api/tasks/" + taskId + "/" + action)
                        .session(session(actor)).header("Origin", ORIGIN)
                        .contentType("application/json").content(mapper.writeValueAsString(request)))
                .andExpect(status().isOk()).andReturn();
        return mapper.readValue(result.getResponse().getContentAsString(), TaskResponse.class).task();
    }

    // 공동 담당자가 실제 상세 조회 API에서 보는 업무 반환
    protected TaskResponse.TaskInfo getTask(User actor) throws Exception {
        var result = mvc.perform(get("/api/tasks/" + id()).session(session(actor)))
                .andExpect(status().isOk()).andReturn();
        return mapper.readValue(result.getResponse().getContentAsString(), TaskResponse.class).task();
    }

    // 실제 인증 인터셉터가 읽는 사용자 ID 세션 준비
    protected MockHttpSession session(User actor) {
        var session = new MockHttpSession();
        session.setAttribute(AuthSession.USER_ID, actor.getId());
        session.setAttribute(AuthSession.LOGGED_IN_AT, clock.instant());
        session.setAttribute(AuthSession.LAST_USED_AT, clock.instant());
        return session;
    }

    // 현재 시험 업무의 문자열 ID 반환
    protected String id() {
        return task.getId().toString();
    }

    // 같은 시각이어도 ID 순서로 원본·취소·재완료를 대조
    protected List<TaskAction> logs() {
        return entityManager.createQuery("select a from TaskAction a where a.taskId = :id order by a.id", TaskAction.class)
                .setParameter("id", task.getId()).getResultList();
    }

    // 다른 실행과 이메일이 겹치지 않는 실제 계정 생성
    protected User account(String emailKey, String name) {
        return persist(new User(emailKey + "@example.com", name, UserStatus.ACTIVE, ownOrg));
    }

    // 현재 테스트 트랜잭션에 저장하며 종료 시 함께 롤백
    protected <T> T persist(T value) {
        entityManager.persist(value);
        return value;
    }
}

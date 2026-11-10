package com.team1.portal.domain.course;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.ApplyCourseImportRequest;
import com.team1.portal.domain.course.dto.CourseAssignees;
import com.team1.portal.domain.course.dto.CourseImportResponse;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseImportJobRepository;
import com.team1.portal.domain.course.service.CourseImportService;
import com.team1.portal.domain.course.service.CourseService;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "portal.auth.allowed-origins=http://localhost:5173")
@Transactional
public abstract class CourseImportApplyPersistenceSupport {

    @Autowired
    protected EntityManager em;

    @Autowired
    protected CourseImportService imports;

    @Autowired
    protected WebApplicationContext web;

    protected MockMvc mvc;

    @Autowired
    protected CourseService courses;

    @Autowired
    protected CourseAssigneeRepository assignments;

    @Autowired
    protected CourseImportJobRepository jobs;

    @Autowired
    protected TaskRepository tasks;

    @Autowired
    protected Clock clock;

    @Autowired
    protected tools.jackson.databind.ObjectMapper mapper;

    protected Business business;
    protected OrgUnit org;
    protected OrgUnit destination;
    protected Area area;
    protected User admin;
    protected User first;
    protected User second;
    protected User moved;
    protected LocalDate start;

    // 독립된 사업·템플릿·후보만 사용하고 시험 종료 시 원본 데이터와 함께 섞이지 않게 롤백
    @BeforeEach
    protected void setUp() throws Exception {
        String key = UUID.randomUUID().toString();
        business = new Business("CSV 적용 " + key, 0, true);
        org = new OrgUnit("CSV 원조직 " + key, 0, true, false);
        destination = new OrgUnit("CSV 새조직 " + key, 0, true, false);
        area = new Area("csv-" + key, "CSV 영역 " + key, 0, true, false);
        em.persist(business);
        em.persist(org);
        em.persist(destination);
        em.persist(area);
        admin = new User(key + "-admin@example.com", "관리자", UserStatus.ACTIVE, null);
        em.persist(admin);
        em.persist(new UserRole(admin, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        first = candidate(key + "-first@example.com", org);
        second = candidate(key + "-second@example.com", org);
        moved = candidate(key + "-moved@example.com", destination);
        em.persist(new TaskTemplate(business, area, new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), "START", "시작 업무", "준비",
                ReferenceType.COURSE_START, 0, null, null, null, null, null, false, 0, List.of(), List.of())));
        em.persist(new TaskTemplate(business, area, new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), "ALWAYS", "상시 업무", null,
                ReferenceType.ALWAYS, null, null, null, null, null, null, false, 1, List.of(), List.of())));
        em.flush();
        mvc = MockMvcBuilders.webAppContextSetup(web).build();
        start = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul"))).plusDays(3);
    }

    // 실제 같은 조직·영역 ASSIGNEE 후보를 구성
    protected User candidate(String email, OrgUnit organization) {
        var user = new User(email, email, UserStatus.ACTIVE, organization);
        em.persist(user);
        em.persist(new UserArea(user, area));
        em.persist(new UserRole(user, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, organization, null, null));
        return user;
    }

    // 기존 등록 서비스로 원래 과정·배정·업무를 생성
    protected Course existing(String name) {
        var response = courses.create(user(), new CreateCourseRequest(business.getId().toString(),
                "CSV-" + UUID.randomUUID(), org.getId().toString(), name, start, start.plusDays(30), null,
                List.of(new CourseAssignees(area.getId().toString(), List.of(first.getId().toString())))));
        return em.find(Course.class, Long.parseLong(response.course().id()));
    }

    // 실제 인증·업로드 API를 거쳐 원래 CSV 미리보기 생성
    protected CourseImportResponse upload(String line) throws Exception {
        String csv = "external_key,business,name,start_date,end_date,org_unit,assignee_" + area.getCode() + "\n" + line + "\n";
        var response = mvc.perform(multipart("/api/admin/courses/import")
                        .file(new MockMultipartFile("file", "courses.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
                        .param("businessId", business.getId().toString()).param("dryRun", "true")
                        .session(session()).header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk()).andReturn();
        return mapper.readValue(response.getResponse().getContentAsString(), CourseImportResponse.class);
    }

    // 과정 전체 정규화 입력을 한 행으로 구성
    protected String line(String key, String name, OrgUnit organization, LocalDate date, String emails) {
        return String.join(",", key, business.getName(), name, date.toString(), date.plusDays(30).toString(),
                organization.getName(), emails);
    }

    // 실제 적용 API에 최초 version과 모든 경고를 전달
    protected CourseImportResponse apply(CourseImportResponse preview) throws Exception {
        var response = mvc.perform(post("/api/admin/imports/" + preview.job().id() + "/apply")
                        .session(session()).header("Origin", "http://localhost:5173").contentType("application/json")
                        .content(mapper.writeValueAsString(new ApplyCourseImportRequest(
                                preview.job().version(), preview.job().requiredWarningKeys()))))
                .andExpect(status().isOk()).andReturn();
        return mapper.readValue(response.getResponse().getContentAsString(), CourseImportResponse.class);
    }

    // 오류가 있는 작업은 HTTP 409이며 일부 행도 저장하지 않음
    protected void assertApplyConflict(CourseImportResponse preview) throws Exception {
        mvc.perform(post("/api/admin/imports/" + preview.job().id() + "/apply")
                        .session(session()).header("Origin", "http://localhost:5173").contentType("application/json")
                        .content(mapper.writeValueAsString(new ApplyCourseImportRequest(
                                preview.job().version(), preview.job().requiredWarningKeys()))))
                .andExpect(status().isConflict());
    }

    // 로그인 구현을 반복하지 않고 실제 DB 사용자 ID와 유효한 세션 시각을 준비
    protected MockHttpSession session() {
        var value = new MockHttpSession();
        value.setAttribute(AuthSession.USER_ID, admin.getId());
        value.setAttribute(AuthSession.LOGGED_IN_AT, clock.instant());
        value.setAttribute(AuthSession.LAST_USED_AT, clock.instant());
        return value;
    }

    // 현재 실제 관리자 사용자 정보를 인증 경계와 같은 형태로 전달
    protected AuthResponse.UserInfo user() {
        return new AuthResponse.UserInfo(admin.getId().toString(), admin.getEmail(), admin.getName(),
                UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }

    // 다른 시험·대상의 감사 이력과 섞지 않고 대상별 실제 건수 확인
    protected long auditCount(long id, String type) {
        return em.createQuery("select count(a) from AuditLog a where a.targetId = :id and a.targetType = :type", Long.class)
                .setParameter("id", id).setParameter("type", type).getSingleResult();
    }
}

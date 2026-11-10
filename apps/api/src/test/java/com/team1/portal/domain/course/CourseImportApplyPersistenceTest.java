package com.team1.portal.domain.course;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.*;
import com.team1.portal.domain.course.entity.*;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseImportJobRepository;
import com.team1.portal.domain.course.service.CourseImportService;
import com.team1.portal.domain.course.service.CourseService;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.auth.session.AuthSession;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "portal.auth.allowed-origins=http://localhost:5173")
@Transactional
class CourseImportApplyPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private CourseImportService imports;

    @Autowired
    private WebApplicationContext web;

    private MockMvc mvc;

    @Autowired
    private CourseService courses;

    @Autowired
    private CourseAssigneeRepository assignments;

    @Autowired
    private CourseImportJobRepository jobs;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private Clock clock;

    @Autowired
    private tools.jackson.databind.ObjectMapper mapper;

    private Business business;
    private OrgUnit org;
    private OrgUnit destination;
    private Area area;
    private User admin;
    private User first;
    private User second;
    private User moved;
    private LocalDate start;

    // 독립된 사업·템플릿·후보만 사용하고 시험 종료 시 원본 데이터와 함께 섞이지 않게 롤백
    @BeforeEach
    void setUp() throws Exception {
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

    // 실제 신규 생성·버전·업무·감사를 확인하고 재전송해도 다시 생성하지 않음
    @Test
    void createsAndReplaysWithoutDuplicating() throws Exception {
        String external = "CSV-" + UUID.randomUUID();
        var preview = upload(line(external, "신규", org, start, first.getEmail()));
        var result = apply(preview);
        em.clear();
        assertEquals(CourseImportJob.Status.APPLIED, result.job().status());
        assertEquals(1, result.job().version());
        assertEquals(1, result.job().result().get("addedCount").asInt());
        assertEquals(2, result.job().result().get("recalculation").get("createdTaskCount").asInt());
        long id = em.createQuery("select c.id from Course c where c.externalKey = :key", Long.class)
                .setParameter("key", external).getSingleResult();
        assertEquals(2, tasks.findAllLockedByCourseId(id).size());
        assertEquals(1, assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(id)).size());
        assertEquals(result, apply(preview));
        assertEquals(1, auditCount(Long.parseLong(preview.job().id()), "COURSE_IMPORT"));
    }

    // T020: 세미콜론 공동 배정을 실제 저장하고 기존 행·업무를 보존하며 부모 버전만 한 번 증가
    // 담당자 칸에 ';'로 여러 명 입력 - 공동 담당으로 등록
    @Test
    void T020_storesSharedAssignmentsAndKeepsExistingRows() throws Exception {
        var course = existing("배정 원본");
        var kept = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(course.getId())).getFirst();
        var before = tasks.findAllLockedByCourseId(course.getId());
        var versions = before.stream().map(Task::getVersion).toList();
        var dates = before.stream().map(Task::getDueDate).toList();
        var preview = upload(line(course.getExternalKey(), course.getName(), org, start,
                first.getEmail() + ";" + second.getEmail()));
        var result = apply(preview);
        em.clear();
        assertEquals(1, em.find(Course.class, course.getId()).getVersion());
        assertEquals(1, em.find(Course.class, course.getId()).getScheduleRevision());
        assertNotNull(em.find(CourseAssignee.class, kept.getId()));
        assertEquals(List.of(first.getId(), second.getId()), assignments
                .findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(course.getId())).stream()
                .map(value -> value.getUser().getId()).toList());
        assertEquals(2, result.job().result().get("assignmentChangedTaskCount").asInt());
        var after = tasks.findAllLockedByCourseId(course.getId());
        assertEquals(versions, after.stream().map(Task::getVersion).toList());
        assertEquals(dates, after.stream().map(Task::getDueDate).toList());
        assertEquals(0, auditCount(course.getId(), "COURSE"));
    }

    // T022: 조직·배정 변경 감사 한 건에 파일명·처리자·시각·건수와 과정 전후 값을 보존
    // 가져오기 적용 - AuditLog 1건(파일명, 처리자, 시각, 건수) + 바뀐 과정별 변경 내용 저장
    @Test
    void T022_auditsOrganizationAndAssignmentChangesTogether() throws Exception {
        var course = existing("이동 원본");
        var preview = upload(line(course.getExternalKey(), "이동 완료", destination, start, moved.getEmail()));
        var result = apply(preview);
        em.clear();
        var saved = em.find(Course.class, course.getId());
        assertEquals(destination.getId(), saved.getOrgUnit().getId());
        assertEquals("이동 완료", saved.getName());
        var audit = em.createQuery("select a from AuditLog a where a.targetType = 'COURSE_IMPORT' and a.targetId = :id",
                        com.team1.portal.domain.audit.entity.AuditLog.class)
                .setParameter("id", Long.parseLong(preview.job().id())).getResultList();
        assertEquals(1, audit.size());
        assertEquals(admin.getId(), audit.getFirst().getActor().getId());
        assertNotNull(audit.getFirst().getCreatedAt());
        var details = mapper.readTree(audit.getFirst().getAfterData());
        assertEquals("courses.csv", details.get("fileName").asString());
        assertEquals("ADMIN", details.get("actorRole").asString());
        assertEquals(1, details.get("result").get("changedCount").asInt());
        assertEquals(1, details.get("courses").size());
        assertEquals("이동 원본", details.get("courses").get(0).get("before").get("name").asString());
        assertEquals("이동 완료", details.get("courses").get(0).get("after").get("name").asString());
        assertEquals(1, saved.getVersion());
        assertEquals(1, saved.getScheduleRevision());
        var current = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(saved.getId()));
        assertEquals(List.of(moved.getId()), current.stream().map(value -> value.getUser().getId()).toList());
        assertEquals(2, result.job().result().get("assignmentChangedTaskCount").asInt());
    }

    // 일정 변경 대상의 업무가 미리보기 후 완료되면 과거 재계산 계획 적용을 거부
    @Test
    void rejectsStaleScheduleTaskStateAfterPreview() throws Exception {
        var course = existing("유지 원본");
        String line = line(course.getExternalKey(), course.getName(), org, start.plusDays(1), first.getEmail());
        var stale = upload(line);
        var task = tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        assertApplyConflict(stale);
        assertEquals(CourseImportJob.Status.PREVIEW, jobs.findById(Long.parseLong(stale.job().id())).orElseThrow().getStatus());
    }

    // 무변경 과정에서 업무가 완료돼도 적용을 허용하고 완료·과정 버전을 보존
    @Test
    void appliesUnchangedRowAfterTaskCompletion() throws Exception {
        var course = existing("무변경 과정");
        var preview = upload(line(course.getExternalKey(), course.getName(), org, start, first.getEmail()));
        var task = tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        var result = apply(preview).job().result();
        em.refresh(course);
        em.refresh(task);
        assertEquals(1, result.get("unchangedCount").asInt());
        assertEquals(0, result.get("recalculation").get("updatedTaskCount").asInt());
        assertEquals(0, course.getVersion());
        assertEquals("DONE", task.getStatus());
    }

    // 같은 파일의 일정 변경은 반영하면서 무변경 과정의 업무 완료는 보존
    @Test
    void appliesMixedRowsAfterUnchangedCourseTaskCompletion() throws Exception {
        var unchanged = existing("무변경 혼합 과정");
        var scheduled = existing("일정 변경 혼합 과정");
        var preview = upload(
                line(unchanged.getExternalKey(), unchanged.getName(), org, start, first.getEmail()) + "\n"
                        + line(scheduled.getExternalKey(), scheduled.getName(), org, start.plusDays(1), first.getEmail())
        );
        var task = tasks.findAllLockedByCourseId(unchanged.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        var result = apply(preview).job().result();
        em.refresh(unchanged);
        em.refresh(scheduled);
        em.refresh(task);
        assertEquals(1, result.get("unchangedCount").asInt());
        assertEquals(1, result.get("changedCount").asInt());
        assertEquals(0, unchanged.getVersion());
        assertEquals(start.plusDays(1), scheduled.getStartDate());
        assertEquals("DONE", task.getStatus());
    }

    // 이름만 바뀌는 과정의 업무 완료는 적용을 막지 않으며 완료 원형을 유지
    @Test
    void appliesDetailsAfterTaskCompletion() throws Exception {
        var course = existing("정보 변경 원본");
        var preview = upload(line(course.getExternalKey(), "변경한 이름", org, start, first.getEmail()));
        var task = tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        assertEquals(1, apply(preview).job().result().get("changedCount").asInt());
        em.refresh(course);
        em.refresh(task);
        assertEquals("변경한 이름", course.getName());
        assertEquals(1, course.getVersion());
        assertEquals("DONE", task.getStatus());
    }

    // 배정만 바꾸면 완료 상태 변경을 허용하고 실제 적용 시점의 남은 TODO만 영향 건수로 계산
    @Test
    void appliesAssignmentsAfterTaskCompletionUsingCurrentTodoCount() throws Exception {
        var course = existing("배정 변경 원본");
        var preview = upload(line(course.getExternalKey(), course.getName(), org, start, second.getEmail()));
        var task = tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        var result = apply(preview).job().result();
        assertEquals(1, result.get("changedCount").asInt());
        assertEquals(1, result.get("assignmentChangedTaskCount").asInt());
        em.refresh(task);
        assertEquals("DONE", task.getStatus());
        assertEquals(List.of(second.getId()), assignments
                .findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(course.getId())).stream()
                .map(value -> value.getUser().getId()).toList());
    }

    // C03: 같은 CSV 재업로드는 전부 그대로이며 두 번째 적용도 업무·과정 버전을 늘리지 않음
    // 같은 CSV를 두 번 가져오기 - 두 번째 미리보기는 전부 '그대로', 할 일 중복 생성 0건
    @Test
    void C03_reimportDoesNotDuplicateTasks() throws Exception {
        String key = "CSV-" + UUID.randomUUID();
        String csv = line(key, "재입력", org, start, first.getEmail());
        apply(upload(csv));
        var course = em.createQuery("select c from Course c where c.externalKey = :key", Course.class)
                .setParameter("key", key).getSingleResult();
        var taskIds = tasks.findAllLockedByCourseId(course.getId()).stream().map(Task::getId).toList();
        long version = course.getVersion();
        var repeated = upload(csv);
        assertEquals(1, repeated.job().summary().unchangedCount());
        assertEquals(0, repeated.job().summary().addedCount());
        assertEquals(0, repeated.job().summary().changedCount());
        assertEquals(1, apply(repeated).job().result().get("unchangedCount").asInt());
        em.clear();
        assertEquals(taskIds, tasks.findAllLockedByCourseId(course.getId()).stream().map(Task::getId).toList());
        assertEquals(version, em.find(Course.class, course.getId()).getVersion());
    }

    // T019: 없는 이메일은 경고로 확인하고 적용하면 과정만 등록되며 담당 배정은 만들지 않음
    // 담당자 칸에 없는 이메일 - 경고 후 미배정으로 등록
    @Test
    void T019_unknownEmailRegistersUnassignedCourseAfterWarningConfirmation() throws Exception {
        String key = "CSV-" + UUID.randomUUID();
        var preview = upload(line(key, "미배정", org, start, UUID.randomUUID() + "@example.com"));
        assertEquals(1, preview.job().summary().warningRowCount());
        assertEquals("UNKNOWN_ASSIGNEE", imports.rows(user(), preview.job().id(), 0, 20)
                .items().getFirst().warnings().getFirst().code());
        apply(preview);
        long id = em.createQuery("select c.id from Course c where c.externalKey = :key", Long.class)
                .setParameter("key", key).getSingleResult();
        assertTrue(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(id)).isEmpty());
    }

    // T021: 파일 누락 안내에 기존 과정을 표시하고 다른 행을 적용해도 기존 과정·업무는 그대로 유지
    // 이전 파일에 있던 과정이 이번 파일에 없음 - 과정을 지우지 않고 미리보기에 '이번 파일에 없음' 표시 (과정별 삭제는 별도 기능)
    @Test
    void T021_missingCourseSurvivesAnotherCourseImport() throws Exception {
        var old = existing("파일 누락");
        var ids = tasks.findAllLockedByCourseId(old.getId()).stream().map(Task::getId).toList();
        var preview = upload(line("CSV-" + UUID.randomUUID(), "다른 과정", org, start, first.getEmail()));
        assertTrue(imports.missingCourses(user(), preview.job().id(), 0, 20).items().stream()
                .anyMatch(value -> value.id().equals(old.getId().toString())));
        apply(preview);
        em.clear();
        assertEquals("파일 누락", em.find(Course.class, old.getId()).getName());
        assertEquals(ids, tasks.findAllLockedByCourseId(old.getId()).stream().map(Task::getId).toList());
    }

    // C05·T036: 빈 외부 키·잘못된 날짜는 각각 오류를 표시하고 정상 행도 함께 적용하지 않음
    // C05의 정상 행 적용 기대는 최신 전체 거부 정책에 따라 검증
    // 외부 키가 빈 줄, 날짜 형식이 틀린 줄이 섞인 CSV - 그 줄만 오류와 사유 표시, 나머지 줄은 적용 가능
    // 오류 줄이 1개 섞인 CSV 적용 - 오류 원인 표시, 전체 미등록
    @Test
    void C05_T036_mixedInvalidRowsRejectEntireImport() throws Exception {
        String good = "CSV-" + UUID.randomUUID();
        String csv = line(good, "정상 행", org, start, first.getEmail()) + "\n"
                + line("", "빈 외부 키", org, start, first.getEmail()) + "\n"
                + line("CSV-" + UUID.randomUUID(), "날짜 오류", org, start, first.getEmail())
                        .replace(start.toString(), "2027-02-30");
        var preview = upload(csv);
        assertEquals(2, preview.job().summary().errorRowCount());
        var rows = imports.rows(user(), preview.job().id(), 0, 20).items();
        assertEquals(CourseImportRow.Disposition.ADDED, rows.get(0).disposition());
        assertTrue(rows.get(1).errors().stream().anyMatch(issue -> issue.field().equals("external_key")));
        assertTrue(rows.get(2).errors().stream().anyMatch(issue -> issue.field().equals("start_date")));
        assertApplyConflict(preview);
        assertEquals(0L, em.createQuery("select count(c) from Course c where c.externalKey = :key", Long.class)
                .setParameter("key", good).getSingleResult());
        assertEquals(CourseImportJob.Status.PREVIEW, jobs.findById(Long.parseLong(preview.job().id())).orElseThrow().getStatus());
    }

    // 비활성 사업·폐쇄 조직의 기존 과정 수정은 실제 CSV HTTP 적용까지 허용
    @Test
    void updatesExistingCourseInInactiveBusinessAndClosedOrganization() throws Exception {
        var course = existing("기존 과정");
        ReflectionTestUtils.setField(org, "active", false);
        ReflectionTestUtils.setField(org, "closed", true);
        ReflectionTestUtils.setField(business, "active", false);
        em.flush();
        var preview = upload(line(course.getExternalKey(), "비활성 참조 수정", org, start, first.getEmail()));
        assertEquals(1, preview.job().summary().changedCount());
        assertEquals(0, preview.job().summary().errorRowCount());
        assertEquals(1, apply(preview).job().result().get("changedCount").asInt());
        em.refresh(course);
        assertEquals("비활성 참조 수정", course.getName());
        assertEquals(1, course.getVersion());
    }

    // 실제 같은 조직·영역 ASSIGNEE 후보를 구성
    private User candidate(String email, OrgUnit organization) {
        var user = new User(email, email, UserStatus.ACTIVE, organization);
        em.persist(user);
        em.persist(new UserArea(user, area));
        em.persist(new UserRole(user, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, organization, null, null));
        return user;
    }

    // 기존 등록 서비스로 원래 과정·배정·업무를 생성
    private Course existing(String name) {
        var response = courses.create(user(), new CreateCourseRequest(business.getId().toString(),
                "CSV-" + UUID.randomUUID(), org.getId().toString(), name, start, start.plusDays(30), null,
                List.of(new CourseAssignees(area.getId().toString(), List.of(first.getId().toString())))));
        return em.find(Course.class, Long.parseLong(response.course().id()));
    }

    // 실제 인증·업로드 API를 거쳐 원래 CSV 미리보기 생성
    private CourseImportResponse upload(String line) throws Exception {
        String csv = "external_key,business,name,start_date,end_date,org_unit,assignee_" + area.getCode() + "\n" + line + "\n";
        var response = mvc.perform(multipart("/api/admin/courses/import")
                        .file(new MockMultipartFile("file", "courses.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)))
                        .param("businessId", business.getId().toString()).param("dryRun", "true")
                        .session(session()).header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk()).andReturn();
        return mapper.readValue(response.getResponse().getContentAsString(), CourseImportResponse.class);
    }

    // 과정 전체 정규화 입력을 한 행으로 구성
    private String line(String key, String name, OrgUnit organization, LocalDate date, String emails) {
        return String.join(",", key, business.getName(), name, date.toString(), date.plusDays(30).toString(),
                organization.getName(), emails);
    }

    // 실제 적용 API에 최초 version과 모든 경고를 전달
    private CourseImportResponse apply(CourseImportResponse preview) throws Exception {
        var response = mvc.perform(post("/api/admin/imports/" + preview.job().id() + "/apply")
                        .session(session()).header("Origin", "http://localhost:5173").contentType("application/json")
                        .content(mapper.writeValueAsString(new ApplyCourseImportRequest(
                                preview.job().version(), preview.job().requiredWarningKeys()))))
                .andExpect(status().isOk()).andReturn();
        return mapper.readValue(response.getResponse().getContentAsString(), CourseImportResponse.class);
    }

    // 오류가 있는 작업은 HTTP 409이며 일부 행도 저장하지 않음
    private void assertApplyConflict(CourseImportResponse preview) throws Exception {
        mvc.perform(post("/api/admin/imports/" + preview.job().id() + "/apply")
                        .session(session()).header("Origin", "http://localhost:5173").contentType("application/json")
                        .content(mapper.writeValueAsString(new ApplyCourseImportRequest(
                                preview.job().version(), preview.job().requiredWarningKeys()))))
                .andExpect(status().isConflict());
    }

    // 로그인 구현을 반복하지 않고 실제 DB 사용자 ID와 유효한 세션 시각을 준비
    private MockHttpSession session() {
        var value = new MockHttpSession();
        value.setAttribute(AuthSession.USER_ID, admin.getId());
        value.setAttribute(AuthSession.LOGGED_IN_AT, clock.instant());
        value.setAttribute(AuthSession.LAST_USED_AT, clock.instant());
        return value;
    }

    // 현재 실제 관리자 사용자 정보를 인증 경계와 같은 형태로 전달
    private AuthResponse.UserInfo user() {
        return new AuthResponse.UserInfo(admin.getId().toString(), admin.getEmail(), admin.getName(),
                UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }

    // 다른 시험·대상의 감사 이력과 섞지 않고 대상별 실제 건수 확인
    private long auditCount(long id, String type) {
        return em.createQuery("select count(a) from AuditLog a where a.targetId = :id and a.targetType = :type", Long.class)
                .setParameter("id", id).setParameter("type", type).getSingleResult();
    }
}

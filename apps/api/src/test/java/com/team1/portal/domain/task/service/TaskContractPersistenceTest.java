package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.calendar.service.ShiftReason;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.dto.CourseImportResponse;
import com.team1.portal.domain.course.dto.ApplyCourseImportRequest;
import org.springframework.mock.web.MockMultipartFile;
import java.nio.charset.StandardCharsets;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.CreateTaskMemoRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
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
import java.util.TimeZone;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@SpringBootTest(properties = "portal.auth.allowed-origins=http://localhost:5173")
@Transactional
class TaskContractPersistenceTest {
    // 엑셀 공통 세트에 명시된 휴일만 사용해 개발 DB의 추가 휴일과 분리
    private static final Set<LocalDate> COMMON_HOLIDAYS = Set.of(
            LocalDate.of(2026, 10, 3), LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 9),
            LocalDate.of(2026, 12, 25), LocalDate.of(2027, 1, 1));
    private static final Instant FIXED_TIME = Instant.parse("2027-04-01T00:00:00Z");
    private static final String ORIGIN = "http://localhost:5173";

    @Autowired
    private EntityManager entityManager;
    @Autowired
    private WebApplicationContext webContext;
    @Autowired
    private AuthUserService authUsers;
    @Autowired
    private ObjectMapper mapper;
    @MockitoBean
    private Clock clock;
    @MockitoBean
    private HolidayRepository holidays;

    private OrgUnit ownOrg;
    private Area ownArea;
    private Area auditArea;
    private Course course;
    private Task task;
    private User first;
    private User second;
    private User leader;
    private User admin;
    private User viewer;
    private MockMvc mvc;

    // 실제 계정·역할·공동 배정과 종료일+1 업무를 저장하고 HTTP에는 실제 서비스 사용
    @BeforeEach
    void setUp() {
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

    // T013·T014·T033: API 완료·재전송·공동 조회·리더 취소·재완료와 실제 DB 이력 검증
    // 완료 시 처리자, 시각, 메모 저장 - 세 값이 모두 기록됨
    // 담당자가 완료 → 리더가 완료 취소 → 담당자가 다시 완료 - 기록이 3건 쌓이고 삭제되는 기록 없음
    // 같은 영역 담당자 2명 중 1명이 완료 - 할 일 완료, 처리자 기록
    @Test
    void T013_T014_T033_completeCancelAndRecompleteThroughApi() throws Exception {
        var request = new CompleteTaskRequest(0L, UUID.randomUUID(), " 첫 완료 ");
        var done = postTask(first, id(), "complete", request);
        assertEquals("DONE", done.status());
        assertEquals(1, done.version());
        assertEquals(first.getId().toString(), done.completedBy().id());
        assertEquals(FIXED_TIME, done.completedAt());
        assertEquals(done, postTask(first, id(), "complete", request));
        entityManager.flush();
        entityManager.clear();
        var original = logs().getFirst();
        assertEquals(1, logs().size());
        assertEquals("첫 완료", original.getMemo());
        assertEquals(UserRoleType.ASSIGNEE, original.getActorRole());
        assertEquals(0L, original.getRequestVersion());
        var originalId = original.getId();
        var originalSnapshot = mapper.readTree(original.getTaskSnapshot());
        assertEquals(id(), originalSnapshot.get("id").asString());
        assertEquals("TODO", originalSnapshot.get("status").asString());
        assertEquals(done.dueDate().toString(), originalSnapshot.get("dueDate").asString());
        var firstView = getTask(first);
        var secondView = getTask(second);
        assertEquals(firstView, secondView);
        assertEquals(first.getId().toString(), secondView.completedBy().id());
        assertEquals(Set.of(first.getId().toString(), second.getId().toString()),
                secondView.assignees().stream().map(value -> value.id())
                        .collect(java.util.stream.Collectors.toSet()));
        var undone = postTask(leader, id(), "cancel-completion",
                new CancelTaskRequest(done.version(), UUID.randomUUID(), done.completionActionLogId(), "취소"));
        var completedAgain = postTask(second, id(), "complete",
                new CompleteTaskRequest(undone.version(), UUID.randomUUID(), "재완료"));
        entityManager.flush();
        entityManager.clear();
        var logs = logs();
        assertEquals(List.of("COMPLETE", "CANCEL_COMPLETION", "COMPLETE"),
                logs.stream().map(TaskAction::getAction).toList());
        assertEquals(originalId, logs.getFirst().getId());
        assertEquals(originalId, logs.get(1).getTargetActionLogId());
        assertEquals(UserRoleType.LEADER, logs.get(1).getActorRole());
        assertEquals(leader.getId(), logs.get(1).getActorId());
        assertEquals(FIXED_TIME, logs.get(1).getCreatedAt());
        assertEquals("취소", logs.get(1).getMemo());
        assertEquals(second.getId(), logs.get(2).getActorId());
        assertEquals(originalSnapshot, mapper.readTree(logs.getFirst().getTaskSnapshot()));
        assertEquals("DONE", completedAgain.status());
        assertEquals(3, completedAgain.version());
        assertEquals(second.getId().toString(), completedAgain.completedBy().id());
        assertEquals(logs.get(2).getId().toString(), completedAgain.completionActionLogId());
    }

    // 비활성 템플릿의 기존 완료도 현재 규칙으로 취소하고 원래 완료 이력·스냅샷은 보존
    @Test
    void cancelsInactiveTemplateTaskWithCurrentDeadlineAndPreservedOriginalHistory() throws Exception {
        var done = postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), "원본 완료"));
        var original = logs().getFirst();
        var originalId = original.getId();
        var originalSnapshot = mapper.readTree(original.getTaskSnapshot());
        var template = org.hibernate.Hibernate.unproxy(
                entityManager.find(TaskTemplate.class, task.getTemplate().getId()), TaskTemplate.class);
        ReflectionTestUtils.setField(template, "active", false);
        ReflectionTestUtils.setField(template, "defaultOffsetDays", 2);
        ReflectionTestUtils.setField(template, "longOffsetDays", null);
        ReflectionTestUtils.setField(template, "shortOffsetDays", null);
        ReflectionTestUtils.setField(template, "title", "변경된 업무");
        ReflectionTestUtils.setField(template, "requiresReview", false);
        entityManager.flush();

        var undone = postTask(admin, id(), "cancel-completion", new CancelTaskRequest(
                done.version(), UUID.randomUUID(), done.completionActionLogId(), "비활성 이후 취소"));

        entityManager.flush();
        entityManager.clear();
        var stored = entityManager.find(Task.class, task.getId());
        assertEquals("TODO", undone.status());
        assertEquals("TODO", stored.getStatus());
        assertEquals(course.getEndDate().plusDays(2), stored.getRawDueDate());
        assertEquals(2, stored.getOffsetDaysSnapshot());
        assertEquals("변경된 업무", stored.getTitleSnapshot());
        assertFalse(stored.isRequiresReviewSnapshot());
        assertFalse(stored.getTemplate().isActive());
        var history = logs();
        assertEquals(List.of("COMPLETE", "CANCEL_COMPLETION"), history.stream().map(TaskAction::getAction).toList());
        assertEquals(originalId, history.getLast().getTargetActionLogId());
        assertEquals(originalSnapshot, mapper.readTree(history.getFirst().getTaskSnapshot()));
        assertEquals("원본 완료", history.getFirst().getMemo());
    }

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

    // P03·P05·T024·T031·T047: 세션 없는 토큰·VIEWER·미배정·자기 취소·열람 전용 관리자 요청 거부
    // P05는 일반 API가 토큰 헤더로 세션 인증을 대체하지 못하는 부분이며 토큰 발급·폐기는 제외
    // 열람 전용 계정이 완료 API 호출 - 거부
    // 서비스 토큰으로 완료 API(일반 API) 호출 - 거부
    // 담당자가 다른 사람에게 배정된 할 일을 완료 API로 직접 호출 - 거부 (화면에서 숨긴 것과 별개로 서버에서 막음)
    // 담당자가 자기 완료를 취소 시도 - 거부
    // 열람 전용 관리자가 과정 등록 API 호출 - 거부
    @Test
    void P03_P05_T024_T031_T047_apiRejectsUnauthorizedChangesWithoutSideEffects() throws Exception {
        var unassigned = account("unassigned-" + UUID.randomUUID(), "미배정 담당자");
        persist(new UserArea(unassigned, entityManager.find(Area.class, ownArea.getId())));
        persist(new UserRole(unassigned, UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT,
                entityManager.find(OrgUnit.class, ownOrg.getId()), null, null));
        var viewerAdmin = account("viewer-admin-" + UUID.randomUUID(), "열람 전용 관리자");
        persist(new UserRole(viewerAdmin, UserRoleType.VIEWER, RoleScopeType.ALL,
                null, null, ViewerTargetRole.ADMIN));
        entityManager.flush();
        var done = postTask(first, id(), "complete",
                new CompleteTaskRequest(0L, UUID.randomUUID(), "권한 검사 전 원본"));
        var completeBody = mapper.writeValueAsString(
                new CompleteTaskRequest(done.version(), UUID.randomUUID(), "거부할 완료"));

        // 일반 API에는 사용자 세션이 필요하며 Bearer·서비스 토큰 헤더만으로 인증하지 않음
        mvc.perform(post("/api/tasks/" + id() + "/complete")
                        .header("Origin", ORIGIN)
                        .header("Authorization", "Bearer test-service-token")
                        .header("X-Service-Token", "test-service-token")
                        .contentType("application/json").content(completeBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        for (var actor : List.of(viewer, unassigned)) {
            mvc.perform(post("/api/tasks/" + id() + "/complete")
                            .session(session(actor)).header("Origin", ORIGIN)
                            .contentType("application/json").content(completeBody))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        mvc.perform(post("/api/tasks/" + id() + "/cancel-completion")
                        .session(session(first)).header("Origin", ORIGIN)
                        .contentType("application/json").content(mapper.writeValueAsString(
                                new CancelTaskRequest(done.version(), UUID.randomUUID(),
                                        done.completionActionLogId(), "자기 완료 취소"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        var create = new CreateCourseRequest(course.getBusiness().getId().toString(),
                UUID.randomUUID().toString(), ownOrg.getId().toString(), "등록 거부 과정",
                course.getStartDate(), course.getEndDate(), null, List.of());
        long courseCount = entityManager.createQuery("select count(c) from Course c", Long.class)
                .getSingleResult();
        mvc.perform(post("/api/admin/courses").session(session(viewerAdmin))
                        .header("Origin", ORIGIN).contentType("application/json")
                        .content(mapper.writeValueAsString(create)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        entityManager.flush();
        entityManager.clear();
        assertEquals(done, getTask(first));
        var stored = logs();
        assertEquals(1, stored.size());
        assertEquals("COMPLETE", stored.getFirst().getAction());
        assertEquals(first.getId(), stored.getFirst().getActorId());
        assertEquals("권한 검사 전 원본", stored.getFirst().getMemo());
        assertEquals(courseCount, entityManager.createQuery("select count(c) from Course c", Long.class)
                .getSingleResult());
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

    // C01: 종료일+1 업무 두 건 중 미완료만 12/31로 재계산하고 완료 12/24·이력 한 건 유지
    @Test
    void C01_scheduleApiRecalculatesOnlyTodoAndRecordsHistory() throws Exception {
        assertCommonEndDateChange(false);
    }

    // C04: CSV에서 종료일만 변경하면 변경 한 건으로 판정하고 C01과 같은 완료 보존·재계산 적용
    @Test
    void C04_csvEndDateChangeUsesSameScheduleRules() throws Exception {
        assertCommonEndDateChange(true);
    }

    // T035: 담당 배정을 교체하면 현재 TODO 담당자는 바뀌고 원래 완료 처리자·이력은 유지
    @Test
    void T035_assignmentApiMovesTodoAndKeepsCompletionHistory() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-11-10T00:00:00Z"));
        var pending = additionalEndTask();
        postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), "원래 담당 완료"));
        entityManager.clear();
        var originalLog = logs().getFirst();
        String snapshot = originalLog.getTaskSnapshot();
        mvc.perform(put("/api/admin/courses/" + course.getId() + "/assignees")
                        .session(session(admin)).header("Origin", ORIGIN).contentType("application/json")
                        .content("{\"version\":0,\"assignees\":[{\"areaId\":\"" + ownArea.getId()
                                + "\",\"userIds\":[\"" + second.getId() + "\"]}]}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/tasks/" + pending.getId()).session(session(second)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.task.assignees[0].id").value(second.getId().toString()))
                .andExpect(jsonPath("$.task.assignees.length()").value(1));
        entityManager.clear();
        assertEquals("TODO", entityManager.find(Task.class, pending.getId()).getStatus());
        assertEquals("DONE", entityManager.find(Task.class, task.getId()).getStatus());
        assertEquals(1, logs().size());
        assertEquals(first.getId(), logs().getFirst().getActorId());
        assertEquals(snapshot, logs().getFirst().getTaskSnapshot());
    }

    // 두 진입 경로에 같은 운영 날짜·휴일·완료/미완료 조건을 적용
    private void assertCommonEndDateChange(boolean csv) throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-11-10T00:00:00Z"));
        var pending = additionalEndTask();
        var done = postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), "원본 완료"));
        assertEquals(LocalDate.of(2026, 12, 24), done.dueDate());
        if (csv) {
            var current = entityManager.find(Course.class, course.getId());
            String contents = "external_key,business,name,start_date,end_date,org_unit\n"
                    + String.join(",", current.getExternalKey(), current.getBusiness().getName(), current.getName(),
                    "2026-01-01", "2026-12-30", ownOrg.getName()) + "\n";
            var uploaded = mvc.perform(multipart("/api/admin/courses/import")
                            .file(new MockMultipartFile("file", "courses.csv", "text/csv", contents.getBytes(StandardCharsets.UTF_8)))
                            .param("businessId", current.getBusiness().getId().toString()).param("dryRun", "true")
                            .session(session(admin)).header("Origin", ORIGIN))
                    .andExpect(status().isOk()).andReturn();
            var preview = mapper.readValue(uploaded.getResponse().getContentAsString(), CourseImportResponse.class);
            assertEquals(1, preview.job().summary().changedCount());
            mvc.perform(post("/api/admin/imports/" + preview.job().id() + "/apply")
                            .session(session(admin)).header("Origin", ORIGIN).contentType("application/json")
                            .content(mapper.writeValueAsString(new ApplyCourseImportRequest(
                                    preview.job().version(), preview.job().requiredWarningKeys()))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.job.result.recalculation.preservedCompletedTaskCount").value(1));
        } else {
            mvc.perform(patch("/api/courses/" + course.getId() + "/schedule")
                            .session(session(admin)).header("Origin", ORIGIN).contentType("application/json")
                            .content("{\"version\":0,\"endDate\":\"2026-12-30\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.recalculation.preservedCompletedTaskCount").value(1));
        }
        entityManager.clear();
        assertEquals(1, entityManager.find(Course.class, course.getId()).getVersion());
        assertEquals(2, entityManager.find(Course.class, course.getId()).getScheduleRevision());
        assertEquals(LocalDate.of(2026, 12, 24), entityManager.find(Task.class, task.getId()).getDueDate());
        assertEquals("DONE", entityManager.find(Task.class, task.getId()).getStatus());
        assertEquals(LocalDate.of(2026, 12, 31), entityManager.find(Task.class, pending.getId()).getDueDate());
        mvc.perform(get("/api/courses/" + course.getId() + "/schedule-changes").session(session(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].source").value(csv ? "CSV_IMPORT" : "SCHEDULE_UPDATE"));
    }

    // 공통 C01 조건의 두 번째 업무는 별도 템플릿으로 만들어 중복 발생분 제약을 지킴
    private Task additionalEndTask() {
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

    // C02: 실제 일정 변경 API 뒤 완료 취소 시 새 마감과 연결 확인 해제 검증
    // C01의 완료 건을 완료 취소 - 리더 확인이 있었다면 함께 해제, 취소 기록 남음, 마감은 새 일정 기준(12/31)으로 다시 표시
    @Test
    void C02_cancellationUsesDecember31AndPreservesCompletionSnapshot() throws Exception {
        when(clock.instant()).thenReturn(Instant.parse("2026-11-10T00:00:00Z"));
        var done = postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), null));
        assertEquals(LocalDate.of(2026, 12, 24), done.dueDate());
        var reviewed = postTask(leader, id(), "review",
                new ReviewTaskRequest(done.version(), UUID.randomUUID(), null));
        mvc.perform(patch("/api/courses/" + course.getId() + "/schedule")
                        .session(session(admin)).header("Origin", ORIGIN).contentType("application/json")
                        .content("{\"version\":0,\"endDate\":\"2026-12-30\"}"))
                .andExpect(status().isOk());
        entityManager.clear();
        assertEquals(LocalDate.of(2026, 12, 30), entityManager.find(Course.class, course.getId()).getEndDate());
        var request = new CancelTaskRequest(
                reviewed.version(), UUID.randomUUID(), done.completionActionLogId(), "완료 취소");
        var result = postTask(admin, id(), "cancel-completion", request);
        assertEquals("TODO", result.status());
        assertEquals(LocalDate.of(2026, 12, 31), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 12, 31), result.dueDate());
        assertNull(result.reviewedBy());
        assertNull(result.completedBy());
        entityManager.clear();
        var logs = logs();
        assertEquals(4, logs.size());
        var rootCancellation = logs.get(2);
        var linkedCancellation = logs.get(3);
        assertEquals("CANCEL_COMPLETION", rootCancellation.getAction());
        assertEquals("CANCEL_REVIEW", linkedCancellation.getAction());
        assertEquals(rootCancellation.getId(), linkedCancellation.getCausedByActionLogId());
        assertEquals(Long.valueOf(done.completionActionLogId()), rootCancellation.getTargetActionLogId());
        assertEquals(Long.valueOf(reviewed.reviewActionLogId()), linkedCancellation.getTargetActionLogId());
        assertEquals(request.requestId(), rootCancellation.getRequestId());
        assertNull(linkedCancellation.getRequestId());
        for (var log : List.of(rootCancellation, linkedCancellation)) {
            assertEquals(admin.getId(), log.getActorId());
            assertEquals(UserRoleType.ADMIN, log.getActorRole());
            assertEquals(clock.instant(), log.getCreatedAt());
            assertEquals("완료 취소", log.getMemo());
        }
        assertEquals("2026-12-24", mapper.readTree(logs.getFirst().getTaskSnapshot()).get("dueDate").asString());
        assertEquals("2026-12-25", mapper.readTree(logs.getFirst().getTaskSnapshot()).get("rawDueDate").asString());
    }

    // T005: 같은 저장값은 JVM 기본 UTC/KST에서 날짜가 같고 처리 시각도 같은 Instant로 응답
    // 모든 날짜·시각을 KST로 처리 (서버가 UTC여도 마감일이 하루 밀리지 않음) - 마감일이 기준일 + 오프셋과 일치
    @Test
    @ResourceLock("java.util.TimeZone.default")
    void T005_httpDatesAndStoredInstantAreStableAcrossServerTimeZones() throws Exception {
        var instant = Instant.parse("2027-04-01T15:30:00Z");
        when(clock.instant()).thenReturn(instant);
        postTask(first, id(), "complete", new CompleteTaskRequest(0L, UUID.randomUUID(), null));
        var originalZone = TimeZone.getDefault();
        try {
            for (String zone : List.of("UTC", "Asia/Seoul")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                var result = mvc.perform(get("/api/tasks/" + id()).session(session(first)))
                        .andExpect(status().isOk()).andReturn();
                var response = mapper.readTree(result.getResponse().getContentAsString()).get("task");
                assertEquals("2026-12-24", response.get("dueDate").asString());
                assertEquals(instant, Instant.parse(response.get("completedAt").asString()));
                assertEquals(LocalDate.of(2027, 4, 2), Instant.parse(response.get("completedAt").asString())
                        .atZone(ZoneId.of("Asia/Seoul")).toLocalDate());
            }
        } finally {
            TimeZone.setDefault(originalZone);
        }
        entityManager.clear();
        assertEquals(instant, logs().getFirst().getCreatedAt());
    }

    // T040: 실제 과정 등록 HTTP 요청이 마지막 월 업무와 4/7 마감을 DB에 저장
    @Test
    void T040_courseApiPersistsLastMonthlyTaskAfterCourseEnd() throws Exception {
        assertMonthlyCourseCreated(7, LocalDate.of(2027, 4, 7), Set.of());
    }

    // T041: 실제 과정 등록 HTTP 요청이 종료일 뒤 토요일 마감을 4/2로 보정해 저장
    @Test
    void T041_courseApiPersistsShiftedLastMonthlyDeadline() throws Exception {
        assertMonthlyCourseCreated(3, LocalDate.of(2027, 4, 2), Set.of(ShiftReason.WEEKEND));
    }

    // 상시 메모는 공동 담당·리더·관리자별로 누적되고 재전송·페이지 조회에도 업무 상태를 바꾸지 않음
    @Test
    void memoApiAccumulatesActorsAndReplaysWithoutChangingTask() throws Exception {
        var target = alwaysTask(ownArea);
        entityManager.flush();
        String path = "/api/tasks/" + target.getId() + "/memos";
        var before = entityManager.find(Task.class, target.getId());
        long version = before.getVersion();
        var updatedAt = before.getUpdatedAt();
        var request = new CreateTaskMemoRequest(UUID.randomUUID(), " 첫 메모 ");
        String firstId = null;
        for (var actor : List.of(first, second, leader, admin)) {
            var body = actor == first ? request
                    : new CreateTaskMemoRequest(UUID.randomUUID(), "추가 메모");
            var result = mvc.perform(post(path).session(session(actor)).header("Origin", ORIGIN)
                            .contentType("application/json").content(mapper.writeValueAsString(body)))
                    .andExpect(status().isCreated()).andReturn();
            var response = mapper.readTree(result.getResponse().getContentAsString()).get("memo");
            String memoId = response.get("id").asString();
            assertEquals(path + "/" + memoId, result.getResponse().getHeader("Location"));
            assertEquals(actor.getId().toString(), response.get("actor").get("id").asString());
            assertEquals(actor == admin ? "ADMIN" : actor == leader ? "LEADER" : "ASSIGNEE",
                    response.get("actor").get("role").asString());
            assertEquals(FIXED_TIME, Instant.parse(response.get("createdAt").asString()));
            if (actor == first) {
                firstId = memoId;
                assertEquals("첫 메모", response.get("content").asString());
            }
        }
        mvc.perform(post(path).session(session(first)).header("Origin", ORIGIN)
                        .contentType("application/json").content(mapper.writeValueAsString(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memo.id").value(firstId));
        mvc.perform(get(path).session(session(second)).param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(4))
                .andExpect(jsonPath("$.totalPages").value(4))
                .andExpect(jsonPath("$.items[0].actor.role").value("ADMIN"));
        mvc.perform(get(path).session(session(first)).param("page", "3").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(firstId));
        mvc.perform(get(path).session(session(first)).param("page", "4").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        entityManager.clear();
        var stored = entityManager.find(Task.class, target.getId());
        assertEquals("TODO", stored.getStatus());
        assertEquals(version, stored.getVersion());
        assertEquals(updatedAt, stored.getUpdatedAt());
        assertNull(stored.getDueDate());
        assertNull(stored.getRawDueDate());
        assertEquals(0L, entityManager.createQuery("select count(a) from TaskAction a where a.taskId = :id", Long.class)
                .setParameter("id", target.getId()).getSingleResult());
    }

    // 보관·대체 뒤 동일 요청은 현재 작성·조회 권한으로 재전송하고 신규 저장과 중복 생성은 차단
    @Test
    void memoApiReplaysAfterArchiveAndSupersessionWithCurrentPermissions() throws Exception {
        var target = alwaysTask(ownArea);
        entityManager.flush();
        String path = "/api/tasks/" + target.getId() + "/memos";
        var adminRequest = new CreateTaskMemoRequest(UUID.randomUUID(), "관리자 원본");
        var assigneeRequest = new CreateTaskMemoRequest(UUID.randomUUID(), "담당자 원본");
        String adminBody = mapper.writeValueAsString(adminRequest);
        String assigneeBody = mapper.writeValueAsString(assigneeRequest);
        var saved = mvc.perform(post(path).session(session(admin)).header("Origin", ORIGIN)
                        .contentType("application/json").content(adminBody))
                .andExpect(status().isCreated()).andReturn();
        String adminMemoId = mapper.readTree(saved.getResponse().getContentAsString())
                .get("memo").get("id").asString();
        var savedAssignee = mvc.perform(post(path).session(session(first)).header("Origin", ORIGIN)
                        .contentType("application/json").content(assigneeBody))
                .andExpect(status().isCreated()).andReturn();
        String assigneeMemoId = mapper.readTree(savedAssignee.getResponse().getContentAsString())
                .get("memo").get("id").asString();

        var managedTask = org.hibernate.Hibernate.unproxy(entityManager.find(Task.class, target.getId()), Task.class);
        ReflectionTestUtils.setField(managedTask, "superseded", true);
        entityManager.flush();
        long version = managedTask.getVersion();
        mvc.perform(post(path).session(session(admin)).header("Origin", ORIGIN)
                        .contentType("application/json").content(adminBody))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memo.id").value(adminMemoId));
        mvc.perform(post(path).session(session(first)).header("Origin", ORIGIN)
                        .contentType("application/json").content(assigneeBody))
                .andExpect(status().isOk()).andExpect(jsonPath("$.memo.id").value(assigneeMemoId));
        String newBody = mapper.writeValueAsString(new CreateTaskMemoRequest(UUID.randomUUID(), "신규 메모"));
        assertMemoRejected(admin, path, newBody, 409);

        var managedCourse = org.hibernate.Hibernate.unproxy(entityManager.find(Course.class, course.getId()), Course.class);
        ReflectionTestUtils.setField(managedCourse, "deletedAt", FIXED_TIME);
        entityManager.flush();
        mvc.perform(post(path).session(session(admin)).header("Origin", ORIGIN)
                        .contentType("application/json").content(adminBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memo.id").value(adminMemoId))
                .andExpect(jsonPath("$.memo.actor.id").value(admin.getId().toString()))
                .andExpect(jsonPath("$.memo.actor.role").value("ADMIN"));
        assertMemoRejected(first, path, assigneeBody, 403);
        assertMemoRejected(admin, path, newBody, 409);
        assertMemoRejected(admin, path, mapper.writeValueAsString(
                new CreateTaskMemoRequest(adminRequest.requestId(), "변경한 내용")), 409);

        entityManager.clear();
        var stored = entityManager.find(Task.class, target.getId());
        assertEquals("TODO", stored.getStatus());
        assertEquals(version, stored.getVersion());
        assertEquals(2L, entityManager.createQuery("select count(m) from TaskMemo m where m.taskId = :id", Long.class)
                .setParameter("id", target.getId()).getSingleResult());
    }

    // 상시 메모의 입력·현재 권한·요청 재사용·보관·대체·일반 업무 제한을 실제 API에서 검증
    @Test
    void memoApiRejectsInvalidInputAndReadOnlyAccess() throws Exception {
        var target = alwaysTask(ownArea);
        var other = alwaysTask(auditArea);
        var managedArea = org.hibernate.Hibernate.unproxy(entityManager.find(Area.class, ownArea.getId()), Area.class);
        ReflectionTestUtils.setField(managedArea, "allowCrossAreaView", true);
        entityManager.flush();
        String path = "/api/tasks/" + target.getId() + "/memos";
        String otherPath = "/api/tasks/" + other.getId() + "/memos";
        var request = new CreateTaskMemoRequest(UUID.randomUUID(), "원본");
        var body = mapper.writeValueAsString(request);
        mvc.perform(post(path).session(session(first)).header("Origin", ORIGIN)
                        .contentType("application/json").content(body)).andExpect(status().isCreated());
        mvc.perform(get(otherPath).session(session(first)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        for (String invalid : List.of("{}", "{\"requestId\":\"bad\",\"content\":\"내용\"}",
                mapper.writeValueAsString(new CreateTaskMemoRequest(UUID.randomUUID(), "  ")),
                mapper.writeValueAsString(new CreateTaskMemoRequest(UUID.randomUUID(), "가".repeat(2001))))) {
            mvc.perform(post(path).session(session(first)).header("Origin", ORIGIN)
                            .contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        for (String query : List.of("page=-1", "size=0", "size=101", "page=2147483647&size=100")) {
            mvc.perform(get(path + "?" + query).session(session(first))).andExpect(status().isBadRequest());
        }
        mvc.perform(post(path).header("Origin", ORIGIN).contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(path).session(session(first)).contentType("application/json").content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        assertMemoRejected(viewer, path, body, 403);
        assertMemoRejected(first, otherPath, body, 403);
        assertMemoRejected(second, path, body, 409);
        assertMemoRejected(admin, otherPath, body, 409);
        assertMemoRejected(first, path, mapper.writeValueAsString(
                new CreateTaskMemoRequest(request.requestId(), "변경")), 409);
        assertMemoRejected(admin, "/api/tasks/" + id() + "/memos", body, 409);
        mvc.perform(get("/api/tasks/" + id() + "/memos").session(session(admin)))
                .andExpect(status().isConflict());
        assertMemoRejected(admin, "/api/tasks/9223372036854775807/memos", body, 404);
        assertMemoRejected(admin, "/api/tasks/0/memos", body, 400);
        var managedTask = org.hibernate.Hibernate.unproxy(entityManager.find(Task.class, target.getId()), Task.class);
        ReflectionTestUtils.setField(managedTask, "superseded", true);
        entityManager.flush();
        assertMemoRejected(admin, path, body, 409);
        ReflectionTestUtils.setField(managedTask, "superseded", false);
        var managedCourse = org.hibernate.Hibernate.unproxy(entityManager.find(Course.class, course.getId()), Course.class);
        ReflectionTestUtils.setField(managedCourse, "deletedAt", FIXED_TIME);
        entityManager.flush();
        assertMemoRejected(admin, path, body, 409);
        mvc.perform(get(path).session(session(first))).andExpect(status().isForbidden());
        mvc.perform(get(path).session(session(admin))).andExpect(status().isOk());
        ReflectionTestUtils.setField(managedCourse, "deletedAt", null);
        var managedOrg = org.hibernate.Hibernate.unproxy(entityManager.find(OrgUnit.class, ownOrg.getId()), OrgUnit.class);
        ReflectionTestUtils.setField(managedOrg, "closed", true);
        entityManager.flush();
        assertMemoRejected(first, path, body, 403);
        ReflectionTestUtils.setField(managedOrg, "closed", false);
        entityManager.createQuery("delete from CourseAssignee a where a.user.id = :user and a.course.id = :course")
                .setParameter("user", first.getId()).setParameter("course", course.getId()).executeUpdate();
        assertMemoRejected(first, path, body, 403);
        entityManager.clear();
        assertEquals(1L, entityManager.createQuery("select count(m) from TaskMemo m where m.taskId = :id", Long.class)
                .setParameter("id", target.getId()).getSingleResult());
    }

    // 업무 상태와 분리된 상시 메모 시험용 업무 생성
    private Task alwaysTask(Area area) {
        var business = entityManager.find(Business.class, course.getBusiness().getId());
        var template = persist(new TaskTemplate(business, entityManager.find(Area.class, area.getId()),
                new CreateTemplateRequest(business.getId().toString(), area.getId().toString(),
                        UUID.randomUUID().toString(), "상시 메모", null, ReferenceType.ALWAYS,
                        null, null, null, null, null, null, false, 0, List.of(), List.of())));
        return persist(new Task(entityManager.find(Course.class, course.getId()), template, 0, null, null, null));
    }

    // 실제 메모 API의 거부 응답과 공통 오류 코드를 함께 검사
    private void assertMemoRejected(
            User actor, // 현재 세션 계정
            String path, // 메모 API 경로
            String body, // 전송할 JSON
            int expectedStatus // 기대 HTTP 오류 상태
    ) throws Exception {
        mvc.perform(post(path).session(session(actor)).header("Origin", ORIGIN)
                        .contentType("application/json").content(body))
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.code").value(switch (expectedStatus) {
                    case 400 -> "VALIDATION_ERROR";
                    case 403 -> "ACCESS_DENIED";
                    case 404 -> "NOT_FOUND";
                    default -> "CONFLICT";
                }));
    }

    // 전용 사업에 월·시작일·종료일 템플릿을 함께 등록해 실제 생성과 저장을 대조
    private void assertMonthlyCourseCreated(
            int offset, // 월 주기 종료일에 더할 달력일
            LocalDate dueDate, // 공통 세트에 따른 기대 최종 마감
            Set<ShiftReason> reasons // DB에 보존돼야 하는 보정 사유
    ) throws Exception {
        var business = persist(new Business("월 등록 " + UUID.randomUUID(), 0, true));
        var template = persist(new TaskTemplate(business, entityManager.find(Area.class, ownArea.getId()),
                new CreateTemplateRequest(business.getId().toString(), ownArea.getId().toString(),
                        UUID.randomUUID().toString(), "월 업무", null, ReferenceType.MONTH_END,
                        offset, null, null, null, null, null, true, 0, List.of(), List.of())));
        for (var type : List.of(ReferenceType.COURSE_START, ReferenceType.COURSE_END)) {
            persist(new TaskTemplate(business, entityManager.find(Area.class, ownArea.getId()),
                    new CreateTemplateRequest(business.getId().toString(), ownArea.getId().toString(),
                            UUID.randomUUID().toString(), "단일 업무", null, type,
                            0, null, null, null, null, null, false, 0, List.of(), List.of())));
        }
        entityManager.flush();
        var request = new CreateCourseRequest(business.getId().toString(), UUID.randomUUID().toString(),
                ownOrg.getId().toString(), "월 등록", LocalDate.of(2027, 1, 31), LocalDate.of(2027, 3, 31), null, List.of());
        var result = mvc.perform(post("/api/admin/courses").session(session(admin)).header("Origin", ORIGIN)
                        .contentType("application/json").content(mapper.writeValueAsString(request)))
                .andExpect(status().isCreated()).andReturn();
        var response = mapper.readTree(result.getResponse().getContentAsString());
        assertEquals(4, response.get("generatedTaskCount").intValue());
        Long courseId = Long.valueOf(response.get("course").get("id").asString());
        entityManager.clear();
        var allTasks = entityManager.createQuery(
                        "select t from Task t where t.course.id = :courseId order by t.periodStart", Task.class)
                .setParameter("courseId", courseId).getResultList();
        assertEquals(4, allTasks.size());
        var stored = allTasks.stream().filter(value -> value.getTemplate().getId().equals(template.getId())).toList();
        assertEquals(2, stored.size());
        assertEquals(LocalDate.of(2027, 1, 31), stored.getFirst().getPeriodStart());
        assertEquals(LocalDate.of(2027, 2, 28), stored.getFirst().getPeriodEnd());
        assertEquals(1, stored.getFirst().getOccurrenceNo());
        assertEquals(LocalDate.of(2027, 3, 1), stored.getLast().getPeriodStart());
        assertEquals(2, stored.getLast().getOccurrenceNo());
        for (var generated : allTasks) {
            assertEquals("TODO", generated.getStatus());
            assertEquals(1, generated.getTemplateRevision());
            assertEquals(0L, generated.getTemplateVersion());
            if (generated.getReferenceTypeSnapshot() != ReferenceType.MONTH_END) {
                assertEquals(0, generated.getOccurrenceNo());
                assertNull(generated.getPeriodStart());
                assertNull(generated.getPeriodEnd());
            }
        }
        assertEquals(LocalDate.of(2027, 3, 31), stored.getLast().getPeriodEnd());
        assertEquals(LocalDate.of(2027, 3, 31).plusDays(offset), stored.getLast().getRawDueDate());
        assertEquals(dueDate, stored.getLast().getDueDate());
        assertEquals(reasons, stored.getLast().getDeadlineAdjustment().shiftReasons());
    }

    // 실제 인증·컨트롤러·서비스를 거쳐 상태 변경 API의 응답 반환
    private TaskResponse.TaskInfo postTask(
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
    private TaskResponse.TaskInfo getTask(User actor) throws Exception {
        var result = mvc.perform(get("/api/tasks/" + id()).session(session(actor)))
                .andExpect(status().isOk()).andReturn();
        return mapper.readValue(result.getResponse().getContentAsString(), TaskResponse.class).task();
    }

    // 테스트가 만든 계정의 실제 DB 역할을 매 요청에서 다시 조회
    private AuthResponse.UserInfo user(User actor) {
        return authUsers.currentUser(actor.getId()).user();
    }

    // 실제 인증 인터셉터가 읽는 사용자 ID 세션 준비
    private MockHttpSession session(User actor) {
        var session = new MockHttpSession();
        session.setAttribute(AuthSession.USER_ID, actor.getId());
        session.setAttribute(AuthSession.LOGGED_IN_AT, clock.instant());
        session.setAttribute(AuthSession.LAST_USED_AT, clock.instant());
        return session;
    }

    // 현재 시험 업무의 문자열 ID 반환
    private String id() {
        return task.getId().toString();
    }

    // 같은 시각이어도 ID 순서로 원본·취소·재완료를 대조
    private List<TaskAction> logs() {
        return entityManager.createQuery("select a from TaskAction a where a.taskId = :id order by a.id", TaskAction.class)
                .setParameter("id", task.getId()).getResultList();
    }

    // 다른 실행과 이메일이 겹치지 않는 실제 계정 생성
    private User account(String emailKey, String name) {
        return persist(new User(emailKey + "@example.com", name, UserStatus.ACTIVE, ownOrg));
    }

    // 현재 테스트 트랜잭션에 저장하며 종료 시 함께 롤백
    private <T> T persist(T value) {
        entityManager.persist(value);
        return value;
    }
}

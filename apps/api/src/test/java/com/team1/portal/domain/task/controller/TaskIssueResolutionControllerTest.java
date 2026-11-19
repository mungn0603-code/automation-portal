package com.team1.portal.domain.task.controller;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.task.repository.TaskIssueRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskIssueResolutionService;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.*;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TaskIssueResolutionControllerTest {
    private static final String URL = "/api/task-issues/7/resolve";
    private static final String ORIGIN = "http://localhost:5173";
    private final TaskIssueRepository issues = mock(TaskIssueRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final Task task = mock(Task.class, RETURNS_DEEP_STUBS);
    private TaskIssue issue;
    private MockMvc mvc;

    // 실제 서비스·정책·인증 경계에 원본 업무와 불일치 저장소를 준비한다.
    @BeforeEach
    void setUp() {
        when(task.getId()).thenReturn(9L);
        when(task.getStatus()).thenReturn("REVIEWED");
        when(task.getTitleSnapshot()).thenReturn("완료 업무");
        when(task.getCourse().getId()).thenReturn(3L);
        when(task.getCourse().getDeletedAt()).thenReturn(null);
        when(task.getCourse().getName()).thenReturn("과정");
        when(task.getCourse().getOrgUnit().getId()).thenReturn(1L);
        when(task.getCourse().getBusiness().getId()).thenReturn(1L);
        when(task.getCourse().getBusiness().isActive()).thenReturn(true);
        when(task.getCourse().getScheduleRevision()).thenReturn(2);
        when(task.getTemplate().getRevision()).thenReturn(1);
        when(task.getArea().getId()).thenReturn(2L);
        issue = new TaskIssue(task, "{\"before\":{},\"expected\":[]}", Instant.EPOCH);
        ReflectionTestUtils.setField(issue, "id", 7L);
        when(issues.findTaskId(7L)).thenReturn(Optional.of(9L));
        when(tasks.findCourseId(9L)).thenReturn(Optional.of(3L));
        var course = task.getCourse();
        when(courses.findLockedById(3L)).thenReturn(Optional.of(course));
        when(tasks.findLockedById(9L)).thenReturn(Optional.of(task));
        when(issues.findLockedById(7L)).thenReturn(Optional.of(issue));
        when(users.getReferenceById(1L)).thenReturn(new User("admin@example.com", "관리자", UserStatus.ACTIVE, null));
        when(session.currentUser(any())).thenReturn(actor("ADMIN"));
        var service = new TaskIssueResolutionService(issues, tasks, courses, users, audits, new TaskReadPolicy(),
                JsonMapper.builder().build(), Clock.fixed(Instant.parse("2026-11-19T03:00:00Z"), ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new TaskIssueResolutionController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of(ORIGIN)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 동일 메모 재전송은 최초 해결자·시각·감사를 유지하고 완료·확인 기록은 건드리지 않는다.
    @Test
    void resolvesOnceAndReplaysWithoutChangingTaskOrAudit() throws Exception {
        mvc.perform(post(URL).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resolutionNote\":\"  확인 완료  \"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.issue.resolvedBy").value("1"))
                .andExpect(jsonPath("$.issue.resolutionNote").value("확인 완료"))
                .andExpect(jsonPath("$.issue.resolvedAt").value("2026-11-19T03:00:00Z"));
        mvc.perform(post(URL).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resolutionNote\":\"확인 완료\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.issue.resolvedAt").value("2026-11-19T03:00:00Z"));
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        var order = inOrder(courses, tasks, issues, audits);
        order.verify(courses).findLockedById(3L);
        order.verify(tasks).findLockedById(9L);
        order.verify(issues).findLockedById(7L);
        order.verify(issues).saveAndFlush(issue);
        order.verify(audits).saveAndFlush(audit.capture());
        assertEquals("RESOLVE_TASK_ISSUE", audit.getValue().getAction());
        assertTrue(audit.getValue().getAfterData().contains("ADMIN"));
        verify(audits, times(1)).saveAndFlush(any());
        verify(tasks, never()).save(any());
        verify(task, never()).complete();
        verify(task, never()).review();
        assertEquals("{\"before\":{},\"expected\":[]}", issue.getDetails());
        mvc.perform(post(URL).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resolutionNote\":\"다른 메모\"}"))
                .andExpect(status().isConflict());
        when(session.currentUser(any())).thenReturn(new AuthResponse(new AuthResponse.UserInfo(
                "2", "other@example.com", "다른 관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)))));
        mvc.perform(post(URL).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resolutionNote\":\"확인 완료\"}"))
                .andExpect(status().isConflict());
        assertEquals(1L, issue.getResolvedBy());
        when(session.currentUser(any())).thenReturn(actor("VIEWER"));
        mvc.perform(post(URL).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resolutionNote\":\"확인 완료\"}"))
                .andExpect(status().isForbidden());
        verify(audits, times(1)).saveAndFlush(any());
    }

    // 조회 가능한 자기 조직 타 영역이라도 실제 리더 처리 범위 밖이면 해결을 거부한다.
    @ParameterizedTest
    @CsvSource({"ADMIN,200", "ORG,200", "AREA,200", "AREA_OTHER_ORG,200", "OTHER_AREA,403", "OTHER_ORG,403",
            "VIEWER,403", "ASSIGNEE,403", "PENDING,403", "INACTIVE,403"})
    void appliesActualProcessingScope(String kind, int expected) throws Exception {
        when(session.currentUser(any())).thenReturn(actor(kind));
        String note = kind.equals("ADMIN") ? "x".repeat(1000) : null;
        String body = note == null ? "{\"resolutionNote\":\"   \"}"
                : "{\"resolutionNote\":\"  " + note + "  \"}";
        mvc.perform(post(URL).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected));
        if (expected == 403) {
            assertNull(issue.getResolvedAt());
            verify(issues, never()).saveAndFlush(any());
            verifyNoInteractions(audits);
        } else {
            assertEquals(note, issue.getResolutionNote());
        }
    }

    // 비활성·보관·대체 상태의 새 해결은 거부하되 성공했던 동일 요청은 보존한다.
    @ParameterizedTest
    @ValueSource(strings = {"ARCHIVED", "SUPERSEDED", "INACTIVE"})
    void rejectsNewResolutionForReadOnlyTaskButKeepsReplay(String state) throws Exception {
        if (state.equals("SUPERSEDED")) {
            when(task.isSuperseded()).thenReturn(true);
        } else if (state.equals("INACTIVE")) {
            when(task.getCourse().getBusiness().isActive()).thenReturn(false);
        } else {
            when(task.getCourse().getDeletedAt()).thenReturn(Instant.EPOCH);
        }
        mvc.perform(post(URL).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict());
        issue.resolve(1L, null, Instant.EPOCH);
        mvc.perform(post(URL).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.issue.resolvedAt").value("1970-01-01T00:00:00Z"));
        verifyNoInteractions(audits);
    }

    // 과도한 메모와 서버 관리 필드 위조는 저장소 접근 전에 차단한다.
    @ParameterizedTest
    @MethodSource("invalidBodies")
    void validatesBodyBeforeMutation(String body) throws Exception {
        mvc.perform(post(URL).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(issues, tasks, courses, audits);
    }

    // 필수 본문·메모 길이·서버 필드 검증에 서로 다른 입력을 제공한다.
    private static Stream<String> invalidBodies() {
        return Stream.of("", "{\"resolutionNote\":\"" + "x".repeat(1001) + "\"}",
                "{\"resolvedBy\":1}", "{\"resolvedAt\":\"2026-11-19T00:00:00Z\"}");
    }

    // 없는 대상·잘못된 ID·Origin·세션 오류를 공통 응답으로 유지한다.
    @Test
    void preservesBoundaryErrors() throws Exception {
        mvc.perform(post("/api/task-issues/99/resolve").header("Origin", ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/task-issues/abc/resolve").header("Origin", ORIGIN)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(post(URL).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(audits);
    }

    // 처리 범위 차이를 실제 역할 메타데이터로 구성한다.
    private AuthResponse actor(String kind) {
        var org = new AuthResponse.OrgUnitInfo((kind.equals("OTHER_ORG") || kind.equals("AREA_OTHER_ORG")) ? "8" : "1", "조직");
        var area = new AuthResponse.AreaInfo(kind.equals("OTHER_AREA") ? "8" : "2", "영역", false);
        var role = switch (kind) {
            case "ORG", "OTHER_ORG" -> new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                    LeaderType.ORG_UNIT, null, org);
            case "AREA", "AREA_OTHER_ORG", "OTHER_AREA" -> new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                    LeaderType.AREA, null, org, area);
            case "VIEWER" -> new AuthResponse.RoleInfo(UserRoleType.VIEWER, RoleScopeType.ALL,
                    null, ViewerTargetRole.LEADER, null);
            case "ASSIGNEE" -> new AuthResponse.RoleInfo(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, org);
            default -> new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null);
        };
        var state = kind.equals("PENDING") ? UserStatus.PENDING
                : kind.equals("INACTIVE") ? UserStatus.INACTIVE : UserStatus.ACTIVE;
        return new AuthResponse(new AuthResponse.UserInfo("1", "admin@example.com", "처리자", state, org, List.of(), List.of(role)));
    }
}

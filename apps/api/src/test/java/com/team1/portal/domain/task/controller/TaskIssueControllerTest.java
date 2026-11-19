package com.team1.portal.domain.task.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.task.repository.TaskIssueRepository;
import com.team1.portal.domain.task.service.TaskIssueReadService;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TaskIssueControllerTest {
    private final TaskIssueRepository issues = mock(TaskIssueRepository.class);
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 조회 서비스와 인증 경계를 사용하고 DB 저장소만 대체한다.
    @BeforeEach
    void setUp() {
        when(session.currentUser(any())).thenReturn(user(UserRoleType.ADMIN, UserStatus.ACTIVE));
        when(businesses.existsById(1L)).thenReturn(true);
        when(businesses.findById(1L)).thenReturn(Optional.of(new Business("사업", 0, true)));
        var service = new TaskIssueReadService(
                issues, businesses, JsonMapper.builder().build(), new TaskReadPolicy()
        );
        mvc = MockMvcBuilders.standaloneSetup(new TaskIssueController(service), new TaskIssueReadController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of()))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 기본 페이지와 고정 정렬·전체 건수를 제공하고 상세 원문은 별도로 읽는다.
    @Test
    @SuppressWarnings("unchecked")
    void returnsPagedSummaryAndStoredDetailWithoutWriting() throws Exception {
        var issue = mock(TaskIssue.class, RETURNS_DEEP_STUBS);
        when(issue.getId()).thenReturn(7L);
        when(issue.getTask().getId()).thenReturn(9L);
        when(issue.getTask().getCourse().getId()).thenReturn(3L);
        when(issue.getTask().getCourse().getName()).thenReturn("과정");
        when(issue.getTask().getCourse().getBusiness().getId()).thenReturn(1L);
        when(issue.getTask().getCourse().getBusiness().isActive()).thenReturn(true);
        when(issue.getTask().getArea().getId()).thenReturn(2L);
        when(issue.getTask().getTitleSnapshot()).thenReturn("완료 업무");
        when(issue.getIssueType()).thenReturn(TaskIssue.Type.SCHEDULE_MISMATCH);
        when(issue.getCreatedAt()).thenReturn(Instant.parse("2026-11-19T00:00:00Z"));
        when(issue.getDetails()).thenReturn("{\"before\":{\"title\":\"원래 업무\"},\"expected\":[]}");
        when(issues.findAll(any(Specification.class), any(Pageable.class)))
                .thenAnswer(call -> new PageImpl<>(List.of(issue), call.getArgument(1), 21));
        when(issues.findById(7L)).thenReturn(Optional.of(issue));
        mvc.perform(get("/api/admin/task-issues").param("businessId", "1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(21)).andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.items[0].taskId").value("9"))
                .andExpect(jsonPath("$.items[0].details").doesNotExist());
        var paging = ArgumentCaptor.forClass(Pageable.class);
        verify(issues).findAll(any(Specification.class), paging.capture());
        assertEquals(Sort.by(Sort.Direction.DESC, "createdAt", "id"), paging.getValue().getSort());
        mvc.perform(get("/api/admin/task-issues/7")).andExpect(status().isOk())
                .andExpect(jsonPath("$.issue.id").value("7"))
                .andExpect(jsonPath("$.details.before.title").value("원래 업무"))
                .andExpect(jsonPath("$.details.expected.length()").value(0));
        when(issues.exists(any(Specification.class))).thenReturn(true);
        mvc.perform(get("/api/task-issues").param("businessId", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(21));
        mvc.perform(get("/api/task-issues/7")).andExpect(status().isOk())
                .andExpect(jsonPath("$.details.before.title").value("원래 업무"));
        var own = new AuthResponse.OrgUnitInfo("1", "조직");
        for (var role : List.of(
                new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.ORG_UNIT, null, own),
                new AuthResponse.RoleInfo(UserRoleType.VIEWER, RoleScopeType.ORG_UNIT, null, ViewerTargetRole.LEADER, own))) {
            when(session.currentUser(any())).thenReturn(new AuthResponse(new AuthResponse.UserInfo("1",
                    "leader@example.com", "조회 사용자", UserStatus.ACTIVE, own, List.of(), List.of(role))));
            mvc.perform(get("/api/task-issues").param("businessId", "1")).andExpect(status().isOk());
            mvc.perform(get("/api/task-issues/7")).andExpect(status().isOk());
        }
        when(issues.exists(any(Specification.class))).thenReturn(false);
        mvc.perform(get("/api/task-issues/7")).andExpect(status().isForbidden());
        verify(issues, never()).save(any());
    }

    // 잘못된 필터·Long 범위·페이지 경계는 조회 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"businessId,0", "businessId,9223372036854775808", "courseId,abc", "state,UNKNOWN",
            "issueType,UNKNOWN", "page,-1", "page,2147483647", "size,0", "size,101"})
    void rejectsInvalidFiltersBeforeQuery(String field, String value) throws Exception {
        var request = get("/api/admin/task-issues");
        if (!field.equals("businessId")) {
            request.param("businessId", "1");
        }
        mvc.perform(request.param(field, value)).andExpect(status().isBadRequest());
        var scoped = get("/api/task-issues");
        if (!field.equals("businessId")) {
            scoped.param("businessId", "1");
        }
        mvc.perform(scoped.param(field, value)).andExpect(status().isBadRequest());
        verifyNoInteractions(issues);
    }

    // 없는 사업·상세와 누락 ID 입력을 구분한다.
    @Test
    void distinguishesMissingTargetsAndRequiredFilters() throws Exception {
        mvc.perform(get("/api/admin/task-issues")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/task-issues").param("businessId", "99")).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/task-issues/99")).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/task-issues/abc")).andExpect(status().isBadRequest());
    }

    // 관리자가 아닌 업무 조회 역할과 비정상 계정은 불일치 원문을 읽지 못한다.
    @ParameterizedTest
    @CsvSource({"LEADER,ACTIVE", "ASSIGNEE,ACTIVE", "VIEWER,ACTIVE", "ADMIN,PENDING", "ADMIN,INACTIVE"})
    void deniesNonAdminAndInactiveAccounts(UserRoleType role, UserStatus status) throws Exception {
        when(session.currentUser(any())).thenReturn(user(role, status));
        mvc.perform(get("/api/admin/task-issues").param("businessId", "1")).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/task-issues/7")).andExpect(status().isForbidden());
        if (role != UserRoleType.LEADER || status != UserStatus.ACTIVE) {
            mvc.perform(get("/api/task-issues").param("businessId", "1")).andExpect(status().isForbidden());
            mvc.perform(get("/api/task-issues/7")).andExpect(status().isForbidden());
        }
        verifyNoInteractions(issues, businesses);
    }

    // 세션이 없으면 목록과 상세 모두 인증 오류를 반환한다.
    @Test
    void requiresAuthentication() throws Exception {
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/admin/task-issues").param("businessId", "1")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/task-issues/7")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/task-issues").param("businessId", "1")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/task-issues/7")).andExpect(status().isUnauthorized());
        verifyNoInteractions(issues, businesses);
    }

    // 실제 역할·계정 상태 조합의 인증 응답을 만든다.
    private AuthResponse user(UserRoleType role, UserStatus status) {
        return new AuthResponse(new AuthResponse.UserInfo("1", "admin@example.com", "관리자", status, null,
                List.of(), List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null))));
    }
}

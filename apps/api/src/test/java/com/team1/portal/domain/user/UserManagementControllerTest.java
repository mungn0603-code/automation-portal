package com.team1.portal.domain.user;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.controller.UserManagementController;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.*;
import com.team1.portal.domain.user.service.UserManagementService;
import com.team1.portal.domain.user.service.UserSettingsService;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentMatchers;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UserManagementControllerTest {
    private final UserRepository users = mock(UserRepository.class);
    private final UserAreaRepository areas = mock(UserAreaRepository.class);
    private final UserRoleRepository roles = mock(UserRoleRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 입력 바인딩·인증·조회 서비스를 연결하고 저장소만 대체한다.
    @BeforeEach
    void setUp() {
        var service = new UserManagementService(users, areas, roles, new TaskReadPolicy());
        mvc = MockMvcBuilders.standaloneSetup(new UserManagementController(service, mock(UserSettingsService.class)))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        when(session.currentUser(any())).thenReturn(current(UserRoleType.ADMIN, UserStatus.ACTIVE));
    }

    // 관리자는 승인 대기 사용자의 저장된 역할과 비활성 영역도 조회하고 개인정보를 캐시하지 않는다.
    @Test
    void returnsPendingUserAndBulkLoadsCurrentAssignments() throws Exception {
        var org = new OrgUnit("조직", 0, true, false);
        ReflectionTestUtils.setField(org, "id", 3L);
        var area = new Area("A", "비활성 영역", 0, false, true);
        ReflectionTestUtils.setField(area, "id", 4L);
        var target = new User("pending@example.com", "대기 사용자", UserStatus.PENDING, org);
        ReflectionTestUtils.setField(target, "id", 7L);
        var role = new UserRole(target, UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                org, LeaderType.AREA, null, area);
        ReflectionTestUtils.setField(role, "id", 10L);
        when(users.findAll(ArgumentMatchers.<Specification<User>>any(), any(Pageable.class))).thenReturn(
                new PageImpl<>(List.of(target), PageRequest.of(0, 20), 1));
        when(areas.findAllByUser_IdIn(List.of(7L))).thenReturn(List.of(new UserArea(target, area)));
        when(roles.findAllByUser_IdIn(List.of(7L))).thenReturn(List.of(role));
        mvc.perform(get("/api/admin/users").param("status", "PENDING").param("q", "  대기  "))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                .andExpect(jsonPath("$.items[0].orgUnit.id").value("3"))
                .andExpect(jsonPath("$.items[0].areas[0].id").value("4"))
                .andExpect(jsonPath("$.items[0].roles[0].area.id").value("4"))
                .andExpect(jsonPath("$.totalElements").value(1));
        verify(areas).findAllByUser_IdIn(List.of(7L));
        verify(roles).findAllByUser_IdIn(List.of(7L));
        when(users.findById(7L)).thenReturn(Optional.of(target));
        mvc.perform(get("/api/admin/users/7"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.user.id").value("7"))
                .andExpect(jsonPath("$.user.roles[0].leaderType").value("AREA"));
    }

    // 빈 목록은 영역·역할 저장소를 추가로 조회하지 않는다.
    @Test
    void handlesEmptyPage() throws Exception {
        when(users.findAll(ArgumentMatchers.<Specification<User>>any(), any(Pageable.class))).thenReturn(
                new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));
        mvc.perform(get("/api/admin/users")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        verifyNoInteractions(areas, roles);
    }

    // 잘못된 필터·ID·페이지는 사용자 저장소 조회 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"orgUnitId,0", "orgUnitId,9223372036854775808", "status,UNKNOWN", "role,UNKNOWN",
            "page,-1", "size,0", "size,101", "page,2147483647",
            "q,aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    void rejectsInvalidFilters(String field, String value) throws Exception {
        mvc.perform(get("/api/admin/users").param(field, value)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(users, areas, roles);
    }

    // 잘못된 상세 경로 ID를 필드가 명시된 입력 오류로 반환한다.
    @Test
    void rejectsInvalidPathId() throws Exception {
        mvc.perform(get("/api/admin/users/9223372036854775808")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("userId"));
        verifyNoInteractions(users, areas, roles);
    }

    // 없는 상세 사용자는404이며 영역·역할 저장소를 추가로 조회하지 않는다.
    @Test
    void rejectsMissingUser() throws Exception {
        mvc.perform(get("/api/admin/users/99")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        verifyNoInteractions(areas, roles);
    }

    // 리더·담당자·열람자는 관리자용 전체 사용자 목록과 상세에 접근하지 못한다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"LEADER", "ASSIGNEE", "VIEWER"})
    void rejectsNonAdminBeforeRepositoryAccess(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(current(role, UserStatus.ACTIVE));
        for (String path : List.of("/api/admin/users", "/api/admin/users/7")) {
            mvc.perform(get(path)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        }
        verifyNoInteractions(users, areas, roles);
    }

    // 관리자 역할이 있어도 승인 대기·비활성 계정은 개인정보를 조회하지 못한다.
    @ParameterizedTest
    @CsvSource({"PENDING,APPROVAL_REQUIRED", "INACTIVE,ACCOUNT_INACTIVE"})
    void rejectsUnavailableAccount(UserStatus state, String code) throws Exception {
        when(session.currentUser(any())).thenReturn(current(UserRoleType.ADMIN, state));
        mvc.perform(get("/api/admin/users")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(code));
        verifyNoInteractions(users, areas, roles);
    }

    // 공통 세션이 없으면 로그인 오류를 유지한다.
    @Test
    void rejectsMissingSession() throws Exception {
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/admin/users")).andExpect(status().isUnauthorized());
        verifyNoInteractions(users, areas, roles);
    }

    // 권한 비교용 현재 사용자를 준비한다.
    private AuthResponse current(UserRoleType role, UserStatus status) {
        return new AuthResponse(new AuthResponse.UserInfo("1", "admin@example.com", "관리자", status,
                null, List.of(), List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null))));
    }
}

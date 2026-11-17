package com.team1.portal.domain.user;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.organization.entity.*;
import com.team1.portal.domain.organization.repository.*;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.controller.UserManagementController;
import com.team1.portal.domain.user.dto.*;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.*;
import com.team1.portal.domain.user.service.*;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UserSettingsControllerTest {
    private final UserRepository users = mock(UserRepository.class);
    private final UserAreaRepository userAreas = mock(UserAreaRepository.class);
    private final UserRoleRepository userRoles = mock(UserRoleRepository.class);
    private final OrgUnitRepository organizations = mock(OrgUnitRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final AuthUserService currentUsers = mock(AuthUserService.class);
    private final AuthSession session = mock(AuthSession.class);
    private final UserManagementLock lock = mock(UserManagementLock.class);
    private final EntityManager em = mock(EntityManager.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final List<UserRole> storedRoles = new ArrayList<>();
    private final List<UserArea> storedAreas = new ArrayList<>();
    private final Map<Long, Area> configuredAreas = new HashMap<>();
    private User target;
    private OrgUnit org;
    private Area area;
    private MockMvc mvc;

    // 실제 검증·변경 서비스를 연결하고 현재 사용자 설정을 반환하는 저장소를 준비한다.
    @BeforeEach
    void setUp() {
        org = new OrgUnit("조직", 0, true, false);
        ReflectionTestUtils.setField(org, "id", 3L);
        area = new Area("A", "영역", 0, true, true);
        ReflectionTestUtils.setField(area, "id", 4L);
        configuredAreas.put(4L, area);
        target = new User("target@example.com", "대상", UserStatus.ACTIVE, org);
        ReflectionTestUtils.setField(target, "id", 7L);
        storedAreas.add(new UserArea(target, area));
        setStoredRole(UserRoleType.ASSIGNEE);
        when(users.findLockedById(7L)).thenReturn(Optional.of(target));
        when(users.incrementSettingsVersion(eq(7L), anyLong())).thenReturn(1);
        when(users.getReferenceById(1L)).thenReturn(new User("admin@example.com", "관리자", UserStatus.ACTIVE, null));
        when(organizations.findById(3L)).thenReturn(Optional.of(org));
        when(areas.findAllById(any())).thenAnswer(call -> {
            Set<Long> ids = call.getArgument(0);
            return ids.stream().map(configuredAreas::get).filter(Objects::nonNull).toList();
        });
        when(userAreas.findAllByUser_Id(7L)).thenAnswer(call -> List.copyOf(storedAreas));
        when(userAreas.findAllByUser_IdIn(List.of(7L))).thenAnswer(call -> List.copyOf(storedAreas));
        when(userRoles.findAllByUser_Id(7L)).thenAnswer(call -> List.copyOf(storedRoles));
        when(userRoles.findAllByUser_IdIn(List.of(7L))).thenAnswer(call -> List.copyOf(storedRoles));
        doAnswer(call -> { storedAreas.removeAll(call.<List<UserArea>>getArgument(0)); return null; })
                .when(userAreas).deleteAll(any());
        when(userAreas.saveAll(any())).thenAnswer(call -> {
            List<UserArea> additions = call.getArgument(0);
            storedAreas.addAll(additions);
            return additions;
        });
        doAnswer(call -> { storedRoles.clear(); return null; }).when(userRoles).deleteAll(any());
        when(userRoles.saveAll(any())).thenAnswer(call -> {
            List<UserRole> additions = call.getArgument(0);
            for (int i = 0; i < additions.size(); i++) {
                ReflectionTestUtils.setField(additions.get(i), "id", (long) i + 20);
            }
            storedRoles.addAll(additions);
            return additions;
        });
        when(session.currentUser(any())).thenReturn(new AuthResponse(current(UserRoleType.ADMIN)));
        when(currentUsers.currentUser(1L)).thenAnswer(call -> session.currentUser(null));
        var policy = new TaskReadPolicy();
        var management = new UserManagementService(users, userAreas, userRoles, policy);
        var support = new UserSettingsSupport(userAreas, userRoles, organizations, areas);
        var settings = new UserSettingsService(users, support, management, lock, currentUsers, policy, em,
                audits, mapper, Clock.fixed(Instant.parse("2026-11-14T15:00:00Z"), ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new UserManagementController(management, settings))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 동일 설정이면 버전 증가·역할 교체·감사를 수행하지 않는다.
    @Test
    void keepsUnchangedSettings() throws Exception {
        perform(request(UserStatus.ACTIVE, "3", "4", UserRoleType.ASSIGNEE))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.user.version").value(0));
        verify(userRoles, never()).deleteAll(any());
        verifyNoInteractions(audits, em);
        verify(users, never()).flush();
    }

    // 역할만 변경해도 명시적으로 버전을 증가시키고 전후 설정을 감사한다.
    @Test
    void incrementsVersionForRoleOnlyChange() throws Exception {
        perform(request(UserStatus.ACTIVE, "3", "4", UserRoleType.VIEWER)).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.roles[0].role").value("VIEWER"));
        verify(users).incrementSettingsVersion(7L, 0L);
        verify(em).refresh(target);
        var captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(captor.capture());
        assertEquals("USER_SETTINGS_UPDATE", captor.getValue().getAction());
        assertTrue(captor.getValue().getBeforeData().contains("ASSIGNEE"));
        assertTrue(captor.getValue().getAfterData().contains("VIEWER"));
        assertFalse(captor.getValue().getAfterData().contains("target@example.com"));
    }

    // 활성 관리자가 한 명뿐일 때 비활성화·관리자 역할 회수를 거부하고 다른 관리자가 있으면 허용한다.
    @ParameterizedTest
    @CsvSource({"1,true,false", "1,false,false", "2,true,true", "2,false,true"})
    void protectsLastActiveAdministrator(long count, boolean deactivate, boolean allowed) throws Exception {
        setStoredRole(UserRoleType.ADMIN);
        when(users.countActiveAdministrators()).thenReturn(count);
        var request = request(deactivate ? UserStatus.INACTIVE : UserStatus.ACTIVE, "3", "4",
                deactivate ? UserRoleType.ADMIN : UserRoleType.ASSIGNEE);
        perform(request).andExpect(status().is(allowed ? 200 : 409));
        if (allowed) {
            verify(audits).saveAndFlush(any());
        } else {
            verifyNoInteractions(audits, em);
            assertEquals(UserStatus.ACTIVE, target.getStatus());
            assertEquals(UserRoleType.ADMIN, storedRoles.getFirst().getRole());
        }
    }

    // 기존 비활성 참조는 유지할 수 있지만 새로운 비활성 조직·영역은 지정하지 못한다.
    @ParameterizedTest
    @CsvSource({"area,true,200", "area,false,400", "organization,true,200", "organization,false,400"})
    void distinguishesRetainedInactiveReferences(String reference, boolean retained, int expected) throws Exception {
        String orgId = "3";
        String areaId = "4";
        if ("area".equals(reference)) {
            if (retained) {
                ReflectionTestUtils.setField(area, "active", false);
            } else {
                var inactive = new Area("B", "새 비활성 영역", 0, false, false);
                ReflectionTestUtils.setField(inactive, "id", 5L);
                configuredAreas.put(5L, inactive);
                areaId = "5";
            }
        } else if (retained) {
            ReflectionTestUtils.setField(org, "active", false);
        } else {
            var inactive = new OrgUnit("새 비활성 조직", 0, false, false);
            ReflectionTestUtils.setField(inactive, "id", 5L);
            when(organizations.findById(5L)).thenReturn(Optional.of(inactive));
            orgId = "5";
        }
        perform(request(UserStatus.INACTIVE, orgId, areaId, UserRoleType.ASSIGNEE))
                .andExpect(status().is(expected));
        if (expected == 400) {
            verifyNoInteractions(audits);
        }
    }

    // 관리 잠금을 기다리는 동안 관리자 역할이 회수되면 대상 변경 전에 다시 거부한다.
    @Test
    void rechecksActorAfterManagementLock() throws Exception {
        when(currentUsers.currentUser(1L)).thenReturn(new AuthResponse(current(UserRoleType.VIEWER)));
        perform(request(UserStatus.INACTIVE, "3", "4", UserRoleType.ASSIGNEE)).andExpect(status().isForbidden());
        verify(lock).acquire(1L);
        verify(users, never()).findLockedById(any());
        verifyNoInteractions(audits);
    }

    // 리더·담당자·열람자는 전체 설정 교체·권한 회수·비활성화를 요청하지 못한다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"LEADER", "ASSIGNEE", "VIEWER"})
    void rejectsNonAdmin(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(current(role)));
        perform(request(UserStatus.INACTIVE, "3", "4", UserRoleType.ASSIGNEE)).andExpect(status().isForbidden());
        verifyNoInteractions(lock, users, audits);
    }

    // 승인 대기 대상·오래된 버전과 PENDING으로 되돌리는 입력을 구분해 거부한다.
    @ParameterizedTest
    @CsvSource({"PENDING,ACTIVE,0,409", "ACTIVE,ACTIVE,1,409", "ACTIVE,PENDING,0,400"})
    void rejectsInvalidStateOrVersion(UserStatus before, UserStatus after, long version, int expected) throws Exception {
        ReflectionTestUtils.setField(target, "status", before);
        var base = request(after, "3", "4", UserRoleType.ASSIGNEE);
        perform(new UpdateUserSettingsRequest(version, after, base.orgUnitId(), base.areaIds(), base.roles()))
                .andExpect(status().is(expected));
        verifyNoInteractions(audits);
    }

    // 기존 복수 영역도 설정 저장 시 한 개로 정리해야 하며 실패하면 현재 설정을 보존한다.
    @ParameterizedTest
    @CsvSource({"true,200", "false,400"})
    void normalizesLegacyMultipleAreas(boolean normalize, int expected) throws Exception {
        var other = new Area("B", "다른 영역", 0, true, false);
        ReflectionTestUtils.setField(other, "id", 5L);
        configuredAreas.put(5L, other);
        storedAreas.add(new UserArea(target, other));
        var base = request(UserStatus.ACTIVE, "3", "4", UserRoleType.ASSIGNEE);
        perform(new UpdateUserSettingsRequest(0L, base.status(), base.orgUnitId(),
                normalize ? List.of("4") : List.of("4", "5"), base.roles()))
                .andExpect(status().is(expected));
        assertEquals(normalize ? 1 : 2, storedAreas.size());
        if (normalize) {
            assertEquals(area, storedAreas.getFirst().getArea());
            verify(audits).saveAndFlush(any());
        } else {
            verifyNoInteractions(audits, em);
            verify(userAreas, never()).deleteAll(any());
            verify(userRoles, never()).deleteAll(any());
        }
    }

    // 허용된 Origin을 포함해 관리자 설정 변경을 요청한다.
    private ResultActions perform(UpdateUserSettingsRequest request) throws Exception {
        return mvc.perform(put("/api/admin/users/7/settings").header("Origin", "http://localhost:5173")
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    // 소속·영역·활성 상태와 비교할 단일 역할 요청을 준비한다.
    private UpdateUserSettingsRequest request(UserStatus status, String orgId, String areaId, UserRoleType role) {
        return new UpdateUserSettingsRequest(0L, status, orgId, List.of(areaId), List.of(
                new ApproveUserRequest.Role(role, role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                        null, role == UserRoleType.VIEWER ? ViewerTargetRole.LEADER : null, null)));
    }

    // 기존 설정을 역할 엔티티의 유효한 조합으로 교체한다.
    private void setStoredRole(UserRoleType role) {
        storedRoles.clear();
        var stored = new UserRole(target, role, role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                role == UserRoleType.ADMIN ? null : org, null, null);
        ReflectionTestUtils.setField(stored, "id", 10L);
        storedRoles.add(stored);
    }

    // 현재 사용자 역할만 달리해 관리자 API의 접근 경계를 비교한다.
    private AuthResponse.UserInfo current(UserRoleType role) {
        return new AuthResponse.UserInfo("1", "admin@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null)));
    }
}

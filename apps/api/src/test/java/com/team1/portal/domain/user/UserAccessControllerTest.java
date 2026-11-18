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
import com.team1.portal.domain.user.controller.UserAccessController;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UserAccessControllerTest {
    private final UserRepository users = mock(UserRepository.class);
    private final UserAreaRepository userAreas = mock(UserAreaRepository.class);
    private final UserRoleRepository roles = mock(UserRoleRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final AuthUserService currentUsers = mock(AuthUserService.class);
    private final AuthSession session = mock(AuthSession.class);
    private final UserManagementLock lock = mock(UserManagementLock.class);
    private final EntityManager em = mock(EntityManager.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final List<UserRole> storedRoles = new ArrayList<>();
    private final List<UserArea> storedAreas = new ArrayList<>();
    private OrgUnit org;
    private Area area;
    private User target;
    private MockMvc mvc;

    // 실제 조회·역할 추가 서비스를 연결하고 기존 설정을 보존하는 저장소를 준비한다.
    @BeforeEach
    void setUp() {
        org = new OrgUnit("내 조직", 0, true, false);
        ReflectionTestUtils.setField(org, "id", 3L);
        area = area(4);
        target = new User("target@example.com", "대상", UserStatus.ACTIVE, org);
        ReflectionTestUtils.setField(target, "id", 7L);
        storedAreas.add(new UserArea(target, area));
        storedRoles.add(storedRole(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, null, 10));
        storedRoles.add(storedRole(UserRoleType.VIEWER, RoleScopeType.ALL, null, ViewerTargetRole.ADMIN, null, 11));
        when(users.findById(7L)).thenReturn(Optional.of(target));
        when(users.findLockedById(7L)).thenReturn(Optional.of(target));
        when(users.incrementSettingsVersion(eq(7L), anyLong())).thenReturn(1);
        when(users.findAll(ArgumentMatchers.<Specification<User>>any(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(target), PageRequest.of(0, 20), 1));
        when(userAreas.findAllByUser_Id(7L)).thenAnswer(call -> List.copyOf(storedAreas));
        when(userAreas.findAllByUser_IdIn(List.of(7L))).thenAnswer(call -> List.copyOf(storedAreas));
        when(roles.findAllByUser_Id(7L)).thenAnswer(call -> List.copyOf(storedRoles));
        when(roles.findAllByUser_IdIn(List.of(7L))).thenAnswer(call -> List.copyOf(storedRoles));
        when(areas.findAllById(any())).thenAnswer(call -> {
            Set<Long> ids = call.getArgument(0);
            return ids.contains(4L) ? List.of(area) : List.of();
        });
        when(roles.saveAll(any())).thenAnswer(call -> {
            List<UserRole> added = call.getArgument(0);
            for (int i = 0; i < added.size(); i++) {
                ReflectionTestUtils.setField(added.get(i), "id", (long) i + 30);
            }
            storedRoles.addAll(added);
            return added;
        });
        var actor = new User("leader@example.com", "리더", UserStatus.ACTIVE, org);
        ReflectionTestUtils.setField(actor, "id", 1L);
        when(users.getReferenceById(1L)).thenReturn(actor);
        when(session.currentUser(any())).thenReturn(new AuthResponse(current(UserRoleType.LEADER, "3")));
        when(currentUsers.currentUser(1L)).thenAnswer(call -> session.currentUser(null));
        var policy = new TaskReadPolicy();
        var management = new UserManagementService(users, userAreas, roles, policy);
        var support = new UserSettingsSupport(userAreas, roles, mock(OrgUnitRepository.class), areas);
        var grants = new UserRoleGrantService(users, roles, support, management, lock, currentUsers, em,
                audits, mapper, Clock.fixed(Instant.parse("2026-11-14T15:00:00Z"), ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new UserAccessController(management, grants))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 관리 범위 조회와 역할 추가는 기존 역할 ID·영역을 유지하고 실제 추가에만 버전·감사를 반영한다.
    @ParameterizedTest
    @CsvSource({"ADMIN,ADMIN,,false", "ADMIN,LEADER,AREA,false", "LEADER,LEADER,ORG_UNIT,false",
            "ADMIN,LEADER,AREA,true", "LEADER,LEADER,ORG_UNIT,true"})
    void addsRolesWithoutReplacingExistingSettings(
            UserRoleType actorRole,
            UserRoleType addedType,
            LeaderType addedLeaderType,
            boolean withAreaLeader
    ) throws Exception {
        var actor = current(actorRole, "3");
        if (withAreaLeader) {
            var combined = new ArrayList<>(actor.roles());
            combined.add(current(UserRoleType.LEADER, "3", LeaderType.AREA).roles().getFirst());
            actor = new AuthResponse.UserInfo(actor.id(), actor.email(), actor.name(), actor.status(),
                    actor.orgUnit(), actor.areas(), combined);
        }
        when(session.currentUser(any())).thenReturn(new AuthResponse(actor));
        mvc.perform(get("/api/users").param("orgUnitId", "3"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/users/7")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.user.version").value(0));
        var addedRole = new ApproveUserRequest.Role(
                addedType, addedType == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                addedLeaderType, null, addedLeaderType == LeaderType.AREA ? "4" : null
        );
        var input = new GrantUserRolesRequest(0L, List.of(
                new ApproveUserRequest.Role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, null), addedRole));
        grant(input).andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.user.roles.length()").value(3));
        assertEquals(List.of(10L, 11L), storedRoles.subList(0, 2).stream().map(UserRole::getId).toList());
        assertEquals(1, storedAreas.size());
        assertEquals(addedType, storedRoles.getLast().getRole());
        assertEquals(addedLeaderType, storedRoles.getLast().getLeaderType());
        verify(roles, never()).deleteAll(any());
        verify(userAreas, never()).saveAll(any());
        verify(userAreas, never()).deleteAll(any());
        verify(users).incrementSettingsVersion(7L, 0L);
        verify(em).refresh(target);
        var captor = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(captor.capture());
        assertEquals("USER_ROLES_GRANT", captor.getValue().getAction());
        assertEquals(1L, captor.getValue().getActor().getId());
        grant(new GrantUserRolesRequest(target.getVersion(), input.roles())).andExpect(status().isOk());
        verify(audits, times(1)).saveAndFlush(any());
        verify(em, times(1)).refresh(target);
    }

    // 리더는 무소속·타 조직 대기자를 발견해 상세 조회하되 기존 역할 부여 제한을 유지한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void discoversPendingUsersWithoutExpandingRoleGrant(boolean assigned) throws Exception {
        var other = new OrgUnit("다른 조직", 0, true, false);
        ReflectionTestUtils.setField(other, "id", 5L);
        ReflectionTestUtils.setField(target, "orgUnit", assigned ? other : null);
        ReflectionTestUtils.setField(target, "status", UserStatus.PENDING);
        mvc.perform(get("/api/users").param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].status").value("PENDING"));
        mvc.perform(get("/api/users/7"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.user.status").value("PENDING"));
        grant(request()).andExpect(status().isForbidden());
        ReflectionTestUtils.setField(target, "status", UserStatus.ACTIVE);
        mvc.perform(get("/api/users/7"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        verifyNoInteractions(audits, em);
    }

    // 영역 리더의 다른 조직·폐쇄 조직 업무 권한을 사용자 상세나 역할 추가에 확대하지 않는다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsOtherOrganizationEvenWhenClosed(boolean closed) throws Exception {
        var other = new OrgUnit("타 조직", 0, true, closed);
        ReflectionTestUtils.setField(other, "id", 5L);
        ReflectionTestUtils.setField(target, "orgUnit", other);
        mvc.perform(get("/api/users/7")).andExpect(status().isForbidden());
        mvc.perform(get("/api/users").param("orgUnitId", "5")).andExpect(status().isForbidden());
        grant(request()).andExpect(status().isForbidden());
        verifyNoInteractions(audits, em);
    }

    // 자기 조직 사용자라도 리더가 관리자·열람자·전체 범위 역할을 부여하지 못한다.
    @ParameterizedTest
    @CsvSource({"ADMIN,ALL,", "VIEWER,ORG_UNIT,LEADER", "ASSIGNEE,ALL,"})
    void rejectsUnpermittedLeaderGrant(UserRoleType role, RoleScopeType scope, ViewerTargetRole viewer) throws Exception {
        grant(new GrantUserRolesRequest(0L, List.of(new ApproveUserRequest.Role(role, scope, null, viewer, null))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(audits, em);
    }

    // 조직 단위 리더는 지정 영역과 관계없이 영역 리더 역할을 위임하지 못한다.
    @ParameterizedTest
    @CsvSource({"ORG_UNIT,4", "ORG_UNIT,9"})
    void rejectsAreaLeaderDelegation(LeaderType actorType, String grantedArea) throws Exception {
        var own = new AuthResponse.OrgUnitInfo("3", "소속");
        var actor = new AuthResponse.UserInfo(
                "1", "leader@example.com", "리더", UserStatus.ACTIVE, own, List.of(),
                List.of(new AuthResponse.RoleInfo(
                        UserRoleType.LEADER, RoleScopeType.ORG_UNIT, actorType, null, own,
                        actorType == LeaderType.AREA ? new AuthResponse.AreaInfo("4", "영역") : null
                ))
        );
        when(session.currentUser(any())).thenReturn(new AuthResponse(actor));
        grant(new GrantUserRolesRequest(0L, List.of(new ApproveUserRequest.Role(
                UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.AREA, null, grantedArea))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        assertEquals(List.of(10L, 11L), storedRoles.stream().map(UserRole::getId).toList());
        assertEquals(0, target.getVersion());
        verify(roles, never()).saveAll(any());
        verify(users, never()).incrementSettingsVersion(anyLong(), anyLong());
        verifyNoInteractions(audits, em);
    }

    // 잠금 뒤 현재 역할로 자기 대상 부여를 판정해 리더 승격을 막고 관리자의 기존 권한은 유지한다.
    @ParameterizedTest
    @CsvSource({"LEADER,LEADER,403", "ADMIN,LEADER,403", "ADMIN,ADMIN,200"})
    void selfGrantUsesCurrentRoleAfterLock(
            UserRoleType initialRole,
            UserRoleType refreshedRole,
            int expectedStatus
    ) throws Exception {
        var before = current(initialRole, "3");
        var after = current(refreshedRole, "3");
        var initial = new AuthResponse.UserInfo(
                "7", target.getEmail(), target.getName(), UserStatus.ACTIVE,
                before.orgUnit(), before.areas(), before.roles()
        );
        var refreshed = new AuthResponse.UserInfo(
                "7", target.getEmail(), target.getName(), UserStatus.ACTIVE,
                after.orgUnit(), after.areas(), after.roles()
        );
        storedRoles.add(storedRole(
                refreshedRole, refreshedRole == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                refreshedRole == UserRoleType.LEADER ? LeaderType.AREA : null, null,
                refreshedRole == UserRoleType.LEADER ? area : null, 12L
        ));
        when(session.currentUser(any())).thenReturn(new AuthResponse(initial));
        when(currentUsers.currentUser(7L)).thenReturn(new AuthResponse(refreshed));
        when(users.getReferenceById(7L)).thenReturn(target);
        grant(request()).andExpect(status().is(expectedStatus));
        verify(lock).acquire(7L);
        verify(currentUsers).currentUser(7L);
        if (expectedStatus == 403) {
            assertEquals(List.of(10L, 11L, 12L), storedRoles.stream().map(UserRole::getId).toList());
            assertEquals(0, target.getVersion());
            verify(users, never()).findLockedById(any());
            verify(roles, never()).saveAll(any());
            verifyNoInteractions(audits, em);
        } else {
            assertEquals(4, storedRoles.size());
            verify(users).incrementSettingsVersion(7L, 0L);
            verify(audits).saveAndFlush(any());
        }
    }

    // 승인 대기와 오래된 버전은 역할 추가로 승인·충돌 검사를 우회하지 못한다.
    @ParameterizedTest
    @CsvSource({"PENDING,0", "ACTIVE,1"})
    void rejectsPendingOrStale(UserStatus state, long version) throws Exception {
        ReflectionTestUtils.setField(target, "status", state);
        ReflectionTestUtils.setField(target, "version", version);
        grant(request()).andExpect(status().isConflict());
        verifyNoInteractions(audits, em);
    }

    // 새 역할의 영역 존재·활성 상태와 조직 폐쇄 여부를 검사한다.
    @ParameterizedTest
    @CsvSource({"ADMIN,missing", "ADMIN,inactive", "ADMIN,closed", "LEADER,closed"})
    void validatesNewRoleReferences(UserRoleType actorRole, String failure) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(current(actorRole, "3")));
        if ("missing".equals(failure)) {
            doReturn(List.of()).when(areas).findAllById(any());
        } else if ("inactive".equals(failure)) {
            ReflectionTestUtils.setField(area, "active", false);
        } else {
            ReflectionTestUtils.setField(org, "closed", true);
        }
        var input = actorRole == UserRoleType.ADMIN
                ? new GrantUserRolesRequest(0L, List.of(new ApproveUserRequest.Role(
                        UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.AREA, null, "4")))
                : request();
        grant(input).andExpect(status().isBadRequest());
        verifyNoInteractions(audits, em);
    }

    // 담당자·담당자 열람 역할 추가에는 활성 공통 영역이 정확히 한 개 필요하다.
    @ParameterizedTest
    @CsvSource({"ASSIGNEE,0,400", "ASSIGNEE,1,200", "ASSIGNEE,2,400",
            "VIEWER,0,400", "VIEWER,1,200", "VIEWER,2,400"})
    void requiresSingleConfiguredAssigneeArea(UserRoleType role, int count, int expected) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(current(UserRoleType.ADMIN, "3")));
        storedRoles.removeIf(value -> value.getRole() == UserRoleType.ASSIGNEE);
        storedAreas.clear();
        if (count >= 1) {
            storedAreas.add(new UserArea(target, area));
        }
        if (count == 2) {
            storedAreas.add(new UserArea(target, area(5L)));
        }
        grant(new GrantUserRolesRequest(0L, List.of(new ApproveUserRequest.Role(
                role, RoleScopeType.ORG_UNIT, null,
                role == UserRoleType.VIEWER ? ViewerTargetRole.ASSIGNEE : null, null))))
                .andExpect(status().is(expected));
        if (expected == 400) {
            verifyNoInteractions(audits, em);
        }
    }

    // 추가 결과가 전체 역할 수 제한을 넘는지 경계값으로 검증한다.
    @ParameterizedTest
    @CsvSource({"19,200", "20,400"})
    void enforcesCombinedRoleLimit(int existing, int expected) throws Exception {
        storedRoles.clear();
        for (int i = 0; i < existing; i++) {
            storedRoles.add(storedRole(UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.AREA,
                    null, area(100 + i), 100 + i));
        }
        grant(new GrantUserRolesRequest(0L, List.of(new ApproveUserRequest.Role(
                UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.ORG_UNIT, null, null))))
                .andExpect(status().is(expected));
    }

    // 잠금 대기 중 조직·리더 유형이 바뀌면 새 사용자 관리 범위로 다시 거부한다.
    @ParameterizedTest
    @CsvSource({"5,ORG_UNIT", "3,AREA"})
    void rechecksOrganizationAfterLock(String organizationId, LeaderType leaderType) throws Exception {
        when(currentUsers.currentUser(1L)).thenReturn(new AuthResponse(
                current(UserRoleType.LEADER, organizationId, leaderType)));
        grant(request()).andExpect(status().isForbidden());
        verify(lock).acquire(1L);
        verifyNoInteractions(audits, em);
    }

    // 담당자·열람자·영역 리더 단독은 사용자 관리 목록·상세·역할 부여 권한을 얻지 않는다.
    @ParameterizedTest
    @CsvSource({"ASSIGNEE,", "VIEWER,", "LEADER,AREA"})
    void rejectsNonManager(UserRoleType role, LeaderType leaderType) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(current(role, "3", leaderType)));
        mvc.perform(get("/api/users")).andExpect(status().isForbidden());
        mvc.perform(get("/api/users").param("status", "PENDING")).andExpect(status().isForbidden());
        mvc.perform(get("/api/users/7")).andExpect(status().isForbidden());
        grant(request()).andExpect(status().isForbidden());
        verifyNoInteractions(users, audits, lock);
    }

    // 실제 소속이 없는 리더에게는 사용자 관리 범위를 추정하지 않는다.
    @Test
    void rejectsLeaderWithoutOrganization() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(current(UserRoleType.LEADER, null)));
        mvc.perform(get("/api/users")).andExpect(status().isForbidden());
        grant(request()).andExpect(status().isForbidden());
        verifyNoInteractions(users, audits, lock);
    }

    // 현재 버전과 리더가 부여할 수 있는 조직 리더 역할로 대표 요청을 준비한다.
    private GrantUserRolesRequest request() {
        return new GrantUserRolesRequest(0L, List.of(new ApproveUserRequest.Role(
                UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.ORG_UNIT, null, null)));
    }

    // 허용 Origin을 포함한 역할 추가 요청을 실행한다.
    private ResultActions grant(GrantUserRolesRequest request) throws Exception {
        return mvc.perform(post("/api/users/7/roles").header("Origin", "http://localhost:5173")
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)));
    }

    // 기존 역할 ID가 보존되는지 확인할 역할 엔티티를 만든다.
    private UserRole storedRole(
            UserRoleType role,
            RoleScopeType scope,
            LeaderType leader,
            ViewerTargetRole viewer,
            Area roleArea,
            long id // 기존 행 ID의 보존 여부를 검증할 값
    ) {
        var result = new UserRole(target, role, scope, scope == RoleScopeType.ORG_UNIT ? org : null,
                leader, viewer, roleArea);
        ReflectionTestUtils.setField(result, "id", id);
        return result;
    }

    // 사용자 관리에 실제 소속 조직을 적용하는 조직 단위 리더·관리자 응답을 준비한다.
    private AuthResponse.UserInfo current(UserRoleType role, String orgId) {
        return current(role, orgId, LeaderType.ORG_UNIT);
    }

    // 영역 리더 단독 차단과 조직 단위 리더 허용을 같은 사용자 정보로 구분한다.
    private AuthResponse.UserInfo current(UserRoleType role, String orgId, LeaderType leaderType) {
        var own = orgId == null ? null : new AuthResponse.OrgUnitInfo(orgId, "소속");
        var roleOrg = own == null ? new AuthResponse.OrgUnitInfo("3", "역할 조직") : own;
        var scope = role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT;
        return new AuthResponse.UserInfo("1", "leader@example.com", "관리자", UserStatus.ACTIVE, own, List.of(),
                List.of(new AuthResponse.RoleInfo(role, scope,
                        role == UserRoleType.LEADER ? leaderType : null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.LEADER : null,
                        scope == RoleScopeType.ORG_UNIT ? roleOrg : null,
                        role == UserRoleType.LEADER && leaderType == LeaderType.AREA
                                ? new AuthResponse.AreaInfo("4", "영역") : null)));
    }

    // 서로 다른 영역 리더 역할을 준비할 ID를 지정한다.
    private Area area(long id) {
        var result = new Area("A" + id, "영역 " + id, 0, true, true);
        ReflectionTestUtils.setField(result, "id", id);
        return result;
    }
}

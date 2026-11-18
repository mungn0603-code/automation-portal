package com.team1.portal.domain.user;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.organization.entity.*;
import com.team1.portal.domain.organization.repository.*;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.controller.UserApprovalController;
import com.team1.portal.domain.user.dto.ApproveUserRequest;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.*;
import com.team1.portal.domain.user.service.*;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.stream.Stream;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.*;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class UserApprovalControllerTest {
    private final UserRepository users = mock(UserRepository.class);
    private final UserAreaRepository userAreas = mock(UserAreaRepository.class);
    private final UserRoleRepository userRoles = mock(UserRoleRepository.class);
    private final OrgUnitRepository organizations = mock(OrgUnitRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-14T15:00:00Z"), ZoneOffset.UTC);
    private User target;
    private OrgUnit org;
    private MockMvc mvc;

    // 실제 승인·관리 조회·인증 서비스를 연결하고 저장소에서 현재 설정을 반환하도록 준비한다.
    @BeforeEach
    void setUp() {
        org = new OrgUnit("조직", 0, true, false);
        ReflectionTestUtils.setField(org, "id", 3L);
        var area = new Area("A", "영역", 0, true, true);
        ReflectionTestUtils.setField(area, "id", 4L);
        target = new User("pending@example.com", "가입자", UserStatus.PENDING, null);
        ReflectionTestUtils.setField(target, "id", 7L);
        var retainedArea = new UserArea(target, area);
        when(users.findLockedById(7L)).thenReturn(Optional.of(target));
        when(users.findById(7L)).thenReturn(Optional.of(target));
        var actor = new User("leader@example.com", "승인자", UserStatus.ACTIVE, org);
        ReflectionTestUtils.setField(actor, "id", 1L);
        when(users.getReferenceById(1L)).thenReturn(actor);
        when(organizations.findById(3L)).thenReturn(Optional.of(org));
        when(areas.findAllById(any())).thenAnswer(call -> {
            Set<Long> ids = call.getArgument(0);
            return ids.contains(4L) ? List.of(area) : List.of();
        });
        var storedAreas = new ArrayList<>(List.of(retainedArea));
        when(userAreas.findAllByUser_Id(7L)).thenAnswer(call -> List.copyOf(storedAreas));
        when(userAreas.findAllByUser_IdIn(List.of(7L))).thenAnswer(call -> List.copyOf(storedAreas));
        doAnswer(call -> {
            List<UserArea> removed = call.getArgument(0);
            storedAreas.removeAll(removed);
            return null;
        }).when(userAreas).deleteAll(any());
        var storedRoles = new AtomicReference<List<UserRole>>(List.of());
        when(userRoles.findAllByUser_IdIn(List.of(7L))).thenAnswer(call -> storedRoles.get());
        when(userRoles.saveAll(any())).thenAnswer(call -> {
            List<UserRole> saved = call.getArgument(0);
            for (int i = 0; i < saved.size(); i++) {
                ReflectionTestUtils.setField(saved.get(i), "id", (long) i + 10);
            }
            storedRoles.set(saved);
            return saved;
        });
        var policy = new TaskReadPolicy();
        var management = new UserManagementService(users, userAreas, userRoles, policy);
        var currentUsers = mock(AuthUserService.class);
        when(currentUsers.currentUser(1L)).thenAnswer(call -> session.currentUser(null));
        var support = new UserSettingsSupport(userAreas, userRoles, organizations, areas);
        var approval = new UserApprovalService(users, support, mock(UserManagementLock.class), currentUsers,
                management, policy, audits, mapper, clock);
        mvc = MockMvcBuilders.standaloneSetup(new UserApprovalController(approval))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        when(session.currentUser(any())).thenReturn(current(UserRoleType.LEADER));
    }

    // 관리자·리더는 허용 범위에서 승인하고 기존 영역 연결을 보존하며 실제 승인자와 전후 설정을 감사한다.
    @ParameterizedTest
    @CsvSource({"ADMIN,false,,false", "ADMIN,false,AREA,false", "ADMIN,true,,false",
            "LEADER,false,,false", "LEADER,false,ORG_UNIT,false", "ADMIN,false,,true", "LEADER,false,,true"})
    void approvesWithinScopeAndPreservesExistingArea(
            UserRoleType role,
            boolean globalAdmin,
            LeaderType grantedLeaderType,
            boolean withAreaLeader
    ) throws Exception {
        var actor = current(role).user();
        if (withAreaLeader) {
            var combined = new ArrayList<>(actor.roles());
            combined.add(current(UserRoleType.LEADER, LeaderType.AREA).user().roles().getFirst());
            actor = new AuthResponse.UserInfo(actor.id(), actor.email(), actor.name(), actor.status(),
                    actor.orgUnit(), actor.areas(), combined);
        }
        when(session.currentUser(any())).thenReturn(new AuthResponse(actor));
        var approvalRequest = request("3", 0);
        if (globalAdmin) {
            approvalRequest = new ApproveUserRequest(0L, null, List.of(), List.of(
                    new ApproveUserRequest.Role(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)
            ));
        } else if (grantedLeaderType != null) {
            approvalRequest = new ApproveUserRequest(0L, "3", List.of("4"), List.of(
                    new ApproveUserRequest.Role(
                            UserRoleType.LEADER, RoleScopeType.ORG_UNIT, grantedLeaderType, null,
                            grantedLeaderType == LeaderType.AREA ? "4" : null
                    )
            ));
        }
        var context = get("/api/users/7/approval-context");
        if (!globalAdmin) {
            context.param("orgUnitId", "3");
        }
        mvc.perform(context)
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.version").value(0)).andExpect(jsonPath("$.userId").value("7"));
        String expectedRole = globalAdmin ? "ADMIN" : (grantedLeaderType == null ? "ASSIGNEE" : "LEADER");
        var approved = mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(approvalRequest)))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.user.status").value("ACTIVE"))
                .andExpect(jsonPath("$.user.roles[0].role").value(expectedRole));
        if (globalAdmin) {
            approved.andExpect(jsonPath("$.user.orgUnit").isEmpty());
        } else {
            approved.andExpect(jsonPath("$.user.orgUnit.id").value("3"));
        }
        assertEquals(UserStatus.ACTIVE, target.getStatus());
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(audit.capture());
        assertEquals("USER_APPROVE", audit.getValue().getAction());
        assertEquals(1L, audit.getValue().getActor().getId());
        assertTrue(audit.getValue().getBeforeData().contains("PENDING"));
        assertTrue(audit.getValue().getAfterData().contains("ACTIVE"));
        assertFalse(audit.getValue().getAfterData().contains("pending@example.com"));
        verify(userAreas).saveAll(List.of());
        mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(approvalRequest)))
                .andExpect(status().isConflict());
        verify(audits, times(1)).saveAndFlush(any());
    }

    // 영역 리더의 다른 조직 업무 권한으로 사용자 소속·요청 조직의 승인 제한을 우회하지 못한다.
    @ParameterizedTest
    @CsvSource({"4,false", "3,true"})
    void rejectsOtherOrganization(String destination, boolean existingOtherOrg) throws Exception {
        if (existingOtherOrg) {
            var other = new OrgUnit("타 조직", 0, true, false);
            ReflectionTestUtils.setField(other, "id", 4L);
            ReflectionTestUtils.setField(target, "orgUnit", other);
        }
        mvc.perform(get("/api/users/7/approval-context").param("orgUnitId", destination))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request(destination, 0))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(audits);
        assertEquals(UserStatus.PENDING, target.getStatus());
    }

    // 리더는 자기 조직에서도 관리자·전체 조직 역할을 부여할 수 없다.
    @ParameterizedTest
    @CsvSource({"ADMIN,,ALL", "VIEWER,ADMIN,ALL", "VIEWER,LEADER,ORG_UNIT"})
    void rejectsGlobalRoleGrant(UserRoleType role, ViewerTargetRole viewerTarget, RoleScopeType scope) throws Exception {
        var request = new ApproveUserRequest(0L, "3", List.of(), List.of(
                new ApproveUserRequest.Role(role, scope, null, viewerTarget, null)));
        mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());
        verifyNoInteractions(audits);
        assertEquals(UserStatus.PENDING, target.getStatus());
    }

    // 리더의 자기 조직 가입 승인에서도 조직 간 처리가 가능한 영역 리더 역할은 부여하지 못한다.
    @ParameterizedTest
    @CsvSource({"ORG_UNIT,4", "ORG_UNIT,9"})
    void rejectsAreaLeaderDelegationOnApproval(LeaderType actorType, String grantedArea) throws Exception {
        var own = new AuthResponse.OrgUnitInfo("3", "조직");
        when(session.currentUser(any())).thenReturn(new AuthResponse(new AuthResponse.UserInfo(
                "1", "leader@example.com", "리더", UserStatus.ACTIVE, own, List.of(),
                List.of(new AuthResponse.RoleInfo(
                        UserRoleType.LEADER, RoleScopeType.ORG_UNIT, actorType, null, own,
                        actorType == LeaderType.AREA ? new AuthResponse.AreaInfo("4", "영역") : null
                ))
        )));
        var input = new ApproveUserRequest(0L, "3", List.of("4"), List.of(new ApproveUserRequest.Role(
                UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.AREA, null, grantedArea
        )));
        mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(input)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        assertEquals(UserStatus.PENDING, target.getStatus());
        assertEquals(0, target.getVersion());
        assertNull(target.getOrgUnit());
        verify(userRoles, never()).saveAll(any());
        verify(userAreas, never()).saveAll(any());
        verifyNoInteractions(audits);
    }

    // 오래된 버전·이미 활성·비활성 대상은 승인하지 않는다.
    @ParameterizedTest
    @CsvSource({"PENDING,1", "ACTIVE,0", "INACTIVE,0"})
    void rejectsStaleOrNonPending(UserStatus state, long version) throws Exception {
        ReflectionTestUtils.setField(target, "status", state);
        mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request("3", version))))
                .andExpect(status().isConflict());
        verifyNoInteractions(audits);
    }

    // 허용 Origin이 없으면 승인 대상 조회 전에 거부한다.
    @Test
    void requiresOrigin() throws Exception {
        mvc.perform(post("/api/users/7/approval").contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request("3", 0))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        verify(users, never()).findLockedById(any());
        verifyNoInteractions(audits);
    }

    // 필수 버전·역할이 누락되면 승인 대상 조회 전에 입력 오류로 거부한다.
    @Test
    void validatesRequiredInput() throws Exception {
        mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"areaIds\":[],\"roles\":[]}"))
                .andExpect(status().isBadRequest());
        verify(users, never()).findLockedById(any());
        verifyNoInteractions(audits);
    }

    // 승인 설정의 중복·필수 영역·역할 조합 오류는 상태 변경 전에400으로 거부한다.
    @ParameterizedTest
    @MethodSource("invalidRequests")
    void rejectsInvalidSettings(ApproveUserRequest request) throws Exception {
        when(session.currentUser(any())).thenReturn(current(UserRoleType.ADMIN));
        mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request)))
                .andExpect(status().isBadRequest());
        assertEquals(UserStatus.PENDING, target.getStatus());
        verify(userRoles, never()).deleteAll(any());
        verifyNoInteractions(audits);
    }

    // 존재하지 않거나 비활성인 참조 설정과 폐쇄 조직으로 승인하지 못한다.
    @ParameterizedTest
    @ValueSource(strings = {"area", "organization", "closed"})
    void rejectsUnavailableReferences(String reference) throws Exception {
        if ("area".equals(reference)) {
            doReturn(List.of()).when(areas).findAllById(any());
        } else if ("organization".equals(reference)) {
            ReflectionTestUtils.setField(org, "active", false);
        } else {
            ReflectionTestUtils.setField(org, "closed", true);
        }
        mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request("3", 0))))
                .andExpect(status().isBadRequest());
        assertEquals(UserStatus.PENDING, target.getStatus());
        verifyNoInteractions(audits);
    }

    // 담당자·열람자·영역 리더 단독에게 승인 정보와 승인 권한을 부여하지 않는다.
    @ParameterizedTest
    @CsvSource({"ASSIGNEE,", "VIEWER,", "LEADER,AREA"})
    void rejectsNonManager(UserRoleType role, LeaderType leaderType) throws Exception {
        when(session.currentUser(any())).thenReturn(current(role, leaderType));
        mvc.perform(get("/api/users/7/approval-context").param("orgUnitId", "3"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/users/7/approval").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(request("3", 0))))
                .andExpect(status().isForbidden());
        verifyNoInteractions(users, audits);
    }

    // 승인 입력의 서로 다른 오류 조합을 독립 실행 사례로 제공한다.
    private static Stream<ApproveUserRequest> invalidRequests() {
        var role = new ApproveUserRequest.Role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, null);
        return Stream.of(
                new ApproveUserRequest(0L, "3", List.of("4", "4"), List.of(role)),
                new ApproveUserRequest(0L, "3", List.of("4", "5"), List.of(role)),
                new ApproveUserRequest(0L, "3", List.of("4"), List.of(role, role)),
                new ApproveUserRequest(0L, "3", List.of(), List.of(role)),
                new ApproveUserRequest(0L, null, List.of("4"), List.of(role)),
                new ApproveUserRequest(0L, "9223372036854775808", List.of("4"), List.of(role)),
                new ApproveUserRequest(0L, "3", List.of("4"), List.of(new ApproveUserRequest.Role(
                        UserRoleType.LEADER, RoleScopeType.ORG_UNIT, null, null, null))),
                new ApproveUserRequest(0L, "3", List.of("4"), List.of(new ApproveUserRequest.Role(
                        UserRoleType.ADMIN, RoleScopeType.ORG_UNIT, null, null, null)))
        );
    }

    // 소속 조직의 활성 담당자 역할 승인 요청을 준비한다.
    private ApproveUserRequest request(String orgId, long version) {
        return new ApproveUserRequest(version, orgId, List.of("4"), List.of(
                new ApproveUserRequest.Role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, null)));
    }

    // 사용자 승인 가능한 조직 단위 리더·관리자의 응답을 준비한다.
    private AuthResponse current(UserRoleType role) {
        return current(role, LeaderType.ORG_UNIT);
    }

    // 영역 리더 단독은 조직이 있어도 승인 권한을 얻지 못하도록 구분한다.
    private AuthResponse current(UserRoleType role, LeaderType leaderType) {
        var orgInfo = new AuthResponse.OrgUnitInfo("3", "조직");
        var area = new AuthResponse.AreaInfo("4", "영역");
        return new AuthResponse(new AuthResponse.UserInfo("1", "leader@example.com", "승인자", UserStatus.ACTIVE,
                orgInfo, List.of(), List.of(new AuthResponse.RoleInfo(role,
                        role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                        role == UserRoleType.LEADER ? leaderType : null, null,
                        role == UserRoleType.LEADER ? orgInfo : null,
                        role == UserRoleType.LEADER && leaderType == LeaderType.AREA ? area : null))));
    }
}

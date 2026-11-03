package com.team1.portal.domain.auth.seed;

import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.user.repository.UserRoleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LoginSeedServiceTest {

    private OrgUnitRepository orgUnits;
    private AreaRepository areas;
    private UserRepository users;
    private UserAreaRepository userAreas;
    private UserRoleRepository userRoles;
    private LoginSeedService service;
    private Map<String, User> storedUsers;

    @BeforeEach
    void setUp() {
        orgUnits = mock(OrgUnitRepository.class);
        areas = mock(AreaRepository.class);
        users = mock(UserRepository.class);
        userAreas = mock(UserAreaRepository.class);
        userRoles = mock(UserRoleRepository.class);
        service = new LoginSeedService(orgUnits, areas, users, userAreas, userRoles);

        // DB 대신 저장된 값을 Map에 보관. 실제 트랜잭션·SQL 검증은 별도 수행
        Map<String, OrgUnit> storedOrgs = new HashMap<>();
        Map<String, Area> storedAreas = new HashMap<>();
        storedUsers = new HashMap<>();
        when(orgUnits.findByName(anyString())).thenAnswer(call ->
                Optional.ofNullable(storedOrgs.get(call.getArgument(0, String.class))));
        when(areas.findByCode(anyString())).thenAnswer(call ->
                Optional.ofNullable(storedAreas.get(call.getArgument(0, String.class))));
        when(users.findByEmail(anyString())).thenAnswer(call ->
                Optional.ofNullable(storedUsers.get(call.getArgument(0, String.class))));

        when(orgUnits.save(any(OrgUnit.class))).thenAnswer(call -> {
            OrgUnit org = call.getArgument(0);
            ReflectionTestUtils.setField(org, "id", (long) storedOrgs.size() + 1);
            storedOrgs.put(org.getName(), org);
            return org;
        });
        when(areas.save(any(Area.class))).thenAnswer(call -> {
            Area area = call.getArgument(0);
            ReflectionTestUtils.setField(area, "id", (long) storedAreas.size() + 1);
            storedAreas.put(area.getCode(), area);
            return area;
        });
        when(users.save(any(User.class))).thenAnswer(call -> {
            User user = call.getArgument(0);
            ReflectionTestUtils.setField(user, "id", (long) storedUsers.size() + 1);
            storedUsers.put(user.getEmail(), user);
            return user;
        });
    }

    // 최소 계정 6종과 영역·역할 연결이 만들어지고, 역할 범위가 V1 규칙에 맞는지 확인
    @Test
    void createsMinimumUsersAndValidRoleScopes() {
        var result = service.apply();

        assertEquals(2, result.orgUnitIds().size());
        assertEquals(1, result.areaIds().size());
        assertEquals(6, result.userIds().size());
        verify(userAreas, times(2)).save(any(UserArea.class));

        var captor = ArgumentCaptor.forClass(UserRole.class);
        verify(userRoles, times(5)).save(captor.capture());
        for (UserRole role : captor.getAllValues()) {
            switch (role.getRole()) {
                case ADMIN, VIEWER -> {
                    assertEquals(RoleScopeType.ALL, role.getScopeType());
                    assertNull(role.getOrgUnit());
                }
                case ASSIGNEE, LEADER -> {
                    assertEquals(RoleScopeType.ORG_UNIT, role.getScopeType());
                    assertSame(role.getUser().getOrgUnit(), role.getOrgUnit());
                    assertNotNull(role.getOrgUnit());
                }
            }
        }
        UserRole leader = captor.getAllValues().stream()
                .filter(role -> role.getRole() == UserRoleType.LEADER).findFirst().orElseThrow();
        UserRole viewer = captor.getAllValues().stream()
                .filter(role -> role.getRole() == UserRoleType.VIEWER).findFirst().orElseThrow();
        assertEquals(LeaderType.ORG_UNIT, leader.getLeaderType());
        assertNull(leader.getViewerTargetRole());
        assertEquals(ViewerTargetRole.ASSIGNEE, viewer.getViewerTargetRole());
        assertNull(viewer.getLeaderType());
        User pending = storedUsers.get("new01@example.com");
        assertEquals(UserStatus.PENDING, pending.getStatus());
        assertNull(pending.getOrgUnit());
        assertEquals(UserStatus.INACTIVE,
                storedUsers.get("user14@example.com").getStatus());
    }

    // 재실행해도 추가 저장하지 않고, 기존 사용자의 이름·상태와 연결 데이터를 유지
    @Test
    void repeatedApplyDoesNotOverwriteExistingUsersOrAddLinks() {
        User existing = new User("user01@example.com", "변경된 이름",
                UserStatus.INACTIVE, null);
        storedUsers.put(existing.getEmail(), existing);
        service.apply();
        // 첫 실행의 호출 기록만 지움. 저장된 데이터와 mock 동작 설정은 유지
        clearInvocations(orgUnits);
        clearInvocations(areas);
        clearInvocations(users);
        clearInvocations(userAreas);
        clearInvocations(userRoles);

        var result = service.apply();

        assertTrue(result.orgUnitIds().isEmpty());
        assertTrue(result.areaIds().isEmpty());
        assertTrue(result.userIds().isEmpty());
        verify(orgUnits, never()).save(any(OrgUnit.class));
        verify(areas, never()).save(any(Area.class));
        verify(users, never()).save(any(User.class));
        verifyNoInteractions(userAreas, userRoles);
        assertSame(existing, storedUsers.get(existing.getEmail()));
        assertEquals("변경된 이름", existing.getName());
        assertEquals(UserStatus.INACTIVE, existing.getStatus());
        assertNull(existing.getOrgUnit());
    }

    // 이름이 같은 기존 조직은 설정을 덮어쓰지 않고 사용자 소속으로 재사용
    @Test
    void existingOrganizationIsReusedByName() {
        OrgUnit existing = new OrgUnit("조직 단위 1", 99, false, true);
        ReflectionTestUtils.setField(existing, "id", 99L);
        when(orgUnits.findByName("조직 단위 1")).thenReturn(Optional.of(existing));

        var result = service.apply();

        assertEquals(1, result.orgUnitIds().size());
        assertSame(existing, storedUsers.get("lead01@example.com").getOrgUnit());
        assertSame(existing, storedUsers.get("user01@example.com").getOrgUnit());
        assertEquals(99, existing.getSortOrder());
        assertFalse(existing.isActive());
        assertTrue(existing.isClosed());
        verify(orgUnits, never()).save(same(existing));
    }

    // 같은 영역 코드가 다른 이름으로 사용 중이어도 임의로 연결하지 않음
    @Test
    void conflictingAreaNameIsRejected() {
        when(areas.findByCode("area1")).thenReturn(Optional.of(
                new Area("area1", "다른 영역", 1, true, false)));

        assertThrows(IllegalStateException.class, service::apply);
        verifyNoInteractions(users, userAreas, userRoles);
    }
}

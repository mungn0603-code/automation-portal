package com.team1.portal.global.seed;

import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.user.repository.UserRoleRepository;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import org.springframework.jdbc.core.JdbcTemplate;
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

class ReferenceSeedServiceTest {

    private BusinessRepository businesses;
    private JdbcTemplate jdbc;
    private Map<String, Business> storedBusinesses;
    private OrgUnitRepository orgUnits;
    private AreaRepository areas;
    private UserRepository users;
    private UserAreaRepository userAreas;
    private UserRoleRepository userRoles;
    private ReferenceSeedService service;
    private Map<String, User> storedUsers;

    @BeforeEach
    void setUp() {
        businesses = mock(BusinessRepository.class);
        jdbc = mock(JdbcTemplate.class);
        storedBusinesses = new HashMap<>();
        when(businesses.findByName(anyString())).thenAnswer(call ->
                Optional.ofNullable(storedBusinesses.get(call.getArgument(0, String.class))));
        when(businesses.save(any(Business.class))).thenAnswer(call -> {
            Business value = call.getArgument(0);
            ReflectionTestUtils.setField(value, "id", (long) storedBusinesses.size() + 1);
            storedBusinesses.put(value.getName(), value);
            return value;
        });
        orgUnits = mock(OrgUnitRepository.class);
        areas = mock(AreaRepository.class);
        users = mock(UserRepository.class);
        userAreas = mock(UserAreaRepository.class);
        userRoles = mock(UserRoleRepository.class);
        service = new ReferenceSeedService(businesses, jdbc, orgUnits, areas, users, userAreas, userRoles);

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

    // 원본 21명과 복수 역할·영역 연결을 모두 생성
    @Test
    void createsOriginalUsersAndValidRoleScopes() {
        var result = service.apply(ReferenceSeedCsv.businesses(), ReferenceSeedCsv.holidays());

        assertEquals(4, result.orgUnitIds().size());
        assertEquals(3, result.areaIds().size());
        assertEquals(21, result.userIds().size());
        verify(userAreas, times(14)).save(any(UserArea.class));

        var captor = ArgumentCaptor.forClass(UserRole.class);
        verify(userRoles, times(20)).save(captor.capture());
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

    // 기존 최소 시드의 계정 ID를 유지하면서 원본 이름·상태·역할을 반영
    @Test
    void repeatedApplySynchronizesOriginalAccountsWithoutCreatingDuplicates() {
        var existing = new User("user01@example.com", "담당자 A", UserStatus.INACTIVE, null);
        ReflectionTestUtils.setField(existing, "id", 100L);
        storedUsers.put(existing.getEmail(), existing);
        service.apply(ReferenceSeedCsv.businesses(), ReferenceSeedCsv.holidays());
        assertSame(existing, storedUsers.get(existing.getEmail()));
        assertEquals(100L, existing.getId());
        assertEquals("강가온", existing.getName());
        assertEquals(UserStatus.ACTIVE, existing.getStatus());
        assertEquals("조직 단위 1", existing.getOrgUnit().getName());


        var result = service.apply(ReferenceSeedCsv.businesses(), ReferenceSeedCsv.holidays());

        assertTrue(result.orgUnitIds().isEmpty());
        assertTrue(result.areaIds().isEmpty());
        assertTrue(result.userIds().isEmpty());
        verify(users, times(20)).save(any());
        verify(userRoles, times(40)).save(any());
    }

    // 조직·영역 리더 역할은 보존하고 user13의 담당 영역은 하나로 정정
    @Test
    void preservesCombinedLeaderAndCorrectsAssigneeArea() {
        service.apply(ReferenceSeedCsv.businesses(), ReferenceSeedCsv.holidays());
        var captor = ArgumentCaptor.forClass(UserRole.class);
        verify(userRoles, times(20)).save(captor.capture());
        var roles = captor.getAllValues().stream()
                .filter(role -> role.getUser().getEmail().equals("lead01@example.com")).toList();
        assertEquals(2, roles.size());
        assertEquals(java.util.Set.of(LeaderType.ORG_UNIT, LeaderType.AREA), roles.stream()
                .map(UserRole::getLeaderType).collect(java.util.stream.Collectors.toSet()));
        assertEquals("영역 2", roles.stream().filter(role -> role.getLeaderType() == LeaderType.AREA)
                .findFirst().orElseThrow().getArea().getName());
        assertTrue(roles.stream().filter(role -> role.getLeaderType() == LeaderType.ORG_UNIT)
                .allMatch(role -> role.getArea() == null));
        var links = ArgumentCaptor.forClass(UserArea.class);
        verify(userAreas, times(14)).save(links.capture());
        assertEquals(java.util.List.of(), links.getAllValues().stream()
                .filter(link -> link.getUser().getEmail().equals("lead01@example.com"))
                .map(link -> link.getArea().getName()).toList());
        assertEquals(java.util.List.of("영역 1"), links.getAllValues().stream()
                .filter(link -> link.getUser().getEmail().equals("user13@example.com"))
                .map(link -> link.getArea().getName()).toList());
    }
    // 기준 데이터 재실행은 기존 사업 ID를 유지하고 원본 설정으로 맞춤
    @Test
    void repeatedSeedSynchronizesBusinessesWithoutDuplicates() {
        var existing = new Business("사업 1", 99, false);
        ReflectionTestUtils.setField(existing, "id", 99L);
        storedBusinesses.put(existing.getName(), existing);

        var first = service.apply(ReferenceSeedCsv.businesses(), ReferenceSeedCsv.holidays());
        var second = service.apply(ReferenceSeedCsv.businesses(), ReferenceSeedCsv.holidays());

        assertEquals(1, first.businessIds().size());
        assertEquals(1, first.existingBusinessCount());
        assertTrue(second.businessIds().isEmpty());
        assertEquals(2, second.existingBusinessCount());
        assertEquals(99L, existing.getId());
        assertTrue(existing.isActive());
        assertEquals(1, existing.getSortOrder());
        verify(businesses, times(1)).save(any());
    }

    // 원본 공휴일 전체를 날짜·출처 기준으로 반영하고 회사 휴무일의 수동 출처 유지
    @Test
    void appliesOriginalHolidaysWithManualSource() {
        var result = service.apply(ReferenceSeedCsv.businesses(), ReferenceSeedCsv.holidays());

        assertEquals(41, result.holidayCount());
        verify(jdbc, times(41)).update(contains("ON CONFLICT (holiday_date, source)"),
                any(Object.class), any(Object.class), any(Object.class));
        verify(jdbc).update(contains("INSERT INTO holidays"),
                eq(java.time.LocalDate.of(2027, 4, 2)), eq("회사 휴무일(예시)"), eq("MANUAL"));
    }
}

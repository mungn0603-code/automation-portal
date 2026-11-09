package com.team1.portal.domain.auth.service;

import com.team1.portal.domain.auth.dto.TestLoginRequest;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.*;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TestLoginServiceTest {
    private final TestLoginAuthenticator auth = mock(TestLoginAuthenticator.class);
    private final LoginUserService users = mock(LoginUserService.class);
    private final UserAreaRepository areas = mock(UserAreaRepository.class);
    private final UserRoleRepository roles = mock(UserRoleRepository.class);
    private final TestLoginService service = new TestLoginService(auth, users,
            new AuthUserService(mock(UserRepository.class), areas, roles));
    private final TestLoginRequest request = new TestLoginRequest("member@example.com", "test-password", null);

    // 비밀번호 실패 시 사용자 조회·생성이나 관계 조회를 하지 않음
    @Test
    void passwordIsCheckedBeforeAnyUserProcessing() {
        doThrow(new BusinessException(ErrorCode.INVALID_CREDENTIALS)).when(auth).verify("test-password");
        assertThrows(BusinessException.class, () -> service.login(request));
        verifyNoInteractions(users, areas, roles);
    }

    // 승인 대기는 역할·영역을 조회하지 않고 빈 배열로 응답
    @Test
    void pendingResponseHasNoRolesOrAreas() {
        User user = new User("member@example.com", "대기", UserStatus.PENDING, null);
        ReflectionTestUtils.setField(user, "id", 9L);
        when(users.resolveUser("member@example.com", null)).thenReturn(user);
        var result = service.login(request).user();
        assertEquals("9", result.id());
        assertEquals(UserStatus.PENDING, result.status());
        assertNull(result.orgUnit());
        assertTrue(result.roles().isEmpty());
        assertTrue(result.areas().isEmpty());
        verifyNoInteractions(areas, roles);
    }

    // 활성 계정의 조직·리더 유형·역할 범위를 DTO와 문자열 ID로 변환
    @Test
    void activeResponseContainsCurrentRoleMetadata() {
        var org = new OrgUnit("조직", 1, true, false);
        ReflectionTestUtils.setField(org, "id", 2L);
        var user = new User("member@example.com", "리더", UserStatus.ACTIVE, org);
        ReflectionTestUtils.setField(user, "id", 8L);
        var area = new com.team1.portal.domain.organization.entity.Area("A2", "리더 영역", 0, true, false);
        ReflectionTestUtils.setField(area, "id", 3L);
        var role = new UserRole(user, UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                org, LeaderType.AREA, null, area);
        when(users.resolveUser("member@example.com", null)).thenReturn(user);
        when(areas.findAllByUser_Id(8L)).thenReturn(List.of());
        when(roles.findAllByUser_Id(8L)).thenReturn(List.of(role));
        var result = service.login(request).user();
        assertEquals("2", result.orgUnit().id());
        assertEquals(UserRoleType.LEADER, result.roles().getFirst().role());
        assertEquals(LeaderType.AREA, result.roles().getFirst().leaderType());
        assertEquals("2", result.roles().getFirst().orgUnit().id());
        assertEquals("3", result.roles().getFirst().area().id());
        assertTrue(result.areas().isEmpty());
        assertNull(result.roles().getFirst().viewerTargetRole());
        var order = inOrder(auth, users);
        order.verify(auth).verify("test-password");
        order.verify(users).resolveUser("member@example.com", null);
    }
}

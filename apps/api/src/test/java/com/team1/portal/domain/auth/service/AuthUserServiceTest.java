package com.team1.portal.domain.auth.service;

import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.*;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuthUserServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final UserAreaRepository areas = mock(UserAreaRepository.class);
    private final UserRoleRepository roles = mock(UserRoleRepository.class);
    private final AuthUserService service = new AuthUserService(users, areas, roles);

    // 사용자 지정 영역의 현재 열람 설정을 반환하고 설정 변경도 다음 조회에 반영
    @Test
    void exposesCurrentCrossAreaViewSetting() {
        var area = new com.team1.portal.domain.organization.entity.Area("A", "담당 영역", 0, true, false);
        ReflectionTestUtils.setField(area, "id", 2L);
        var user = new User("test@example.com", "담당자", UserStatus.ACTIVE, null);
        ReflectionTestUtils.setField(user, "id", 7L);
        when(users.findById(7L)).thenReturn(Optional.of(user));
        when(areas.findAllByUser_Id(7L)).thenReturn(java.util.List.of(
                new com.team1.portal.domain.user.entity.UserArea(user, area)));
        assertFalse(service.currentUser(7L).user().areas().getFirst().allowCrossAreaView());
        area.applySeedData("담당 영역", 0, true, true);
        assertTrue(service.currentUser(7L).user().areas().getFirst().allowCrossAreaView());
    }

    // 삭제된 사용자 ID는 인증 만료로 처리
    @Test
    void missingUserIsUnauthenticated() {
        when(users.findById(7L)).thenReturn(Optional.empty());
        var error = assertThrows(BusinessException.class, () -> service.currentUser(7L));
        assertEquals(ErrorCode.UNAUTHENTICATED, error.getErrorCode());
        verifyNoInteractions(areas, roles);
    }

    // 로그인 후 비활성화된 계정은 관계 조회 전에 거부
    @Test
    void inactiveUserIsRejected() {
        when(users.findById(7L)).thenReturn(Optional.of(
                new User("test@example.com", "사용자", UserStatus.INACTIVE, null)));
        var error = assertThrows(BusinessException.class, () -> service.currentUser(7L));
        assertEquals(ErrorCode.ACCOUNT_INACTIVE, error.getErrorCode());
        verifyNoInteractions(areas, roles);
    }

    // 승인 대기도 현재 사용자 조회를 허용하고 빈 역할·영역을 반환
    @Test
    void pendingUserCanReadCurrentStatus() {
        var user = new User("test@example.com", "대기", UserStatus.PENDING, null);
        ReflectionTestUtils.setField(user, "id", 7L);
        when(users.findById(7L)).thenReturn(Optional.of(user));
        var response = service.currentUser(7L).user();
        assertEquals(UserStatus.PENDING, response.status());
        assertTrue(response.roles().isEmpty());
        assertTrue(response.areas().isEmpty());
        verifyNoInteractions(areas, roles);
    }
}

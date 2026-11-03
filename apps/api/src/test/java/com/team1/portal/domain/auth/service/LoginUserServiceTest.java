package com.team1.portal.domain.auth.service;

import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LoginUserServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final LoginUserService service = new LoginUserService(users);

    // 기존 활성·승인 대기 계정은 이름 입력 없이 재사용하고 저장된 이름 유지
    @Test
    void existingActiveOrPendingUserDoesNotRequireNameOrChangeIt() {
        for (UserStatus status : new UserStatus[]{UserStatus.ACTIVE, UserStatus.PENDING}) {
            User existing = new User("member@example.com", "기존 이름", status, null);
            when(users.findByEmail("member@example.com")).thenReturn(Optional.of(existing));
            assertSame(existing, service.resolveUser(" MEMBER@EXAMPLE.COM ", null));
            assertSame(existing, service.resolveUser("member@example.com", "변경 요청"));
            assertEquals("기존 이름", existing.getName());
        }
        verify(users, never()).insertPendingIfAbsent(anyString(), anyString());
    }

    // 비활성 계정은 로그인 거부하고 새 계정을 생성하지 않음
    @Test
    void inactiveUserIsRejected() {
        when(users.findByEmail("member@example.com")).thenReturn(Optional.of(
                new User("member@example.com", "비활성", UserStatus.INACTIVE, null)));
        var error = assertThrows(BusinessException.class,
                () -> service.resolveUser("member@example.com", null));
        assertEquals(ErrorCode.ACCOUNT_INACTIVE, error.getErrorCode());
        verify(users, never()).insertPendingIfAbsent(anyString(), anyString());
    }

    // 신규 이메일·이름을 정규화하고 조직 없는 승인 대기 계정 생성
    @Test
    void newUserNameIsNormalizedBeforePendingInsert() {
        User created = new User("new@example.com", "신규", UserStatus.PENDING, null);
        when(users.findByEmail("new@example.com")).thenReturn(Optional.empty()).thenReturn(Optional.of(created));
        when(users.insertPendingIfAbsent("new@example.com", "신규")).thenReturn(1);

        assertSame(created, service.resolveUser(" NEW@EXAMPLE.COM ", " 신규 "));
        verify(users).insertPendingIfAbsent("new@example.com", "신규");
        assertEquals(UserStatus.PENDING, created.getStatus());
        assertNull(created.getOrgUnit());
    }

    // 다른 요청이 먼저 생성한 상황을 모의하여 기존 계정 재사용·이름 보존 확인
    @Test
    void concurrentInsertWinnerIsReusedWithoutOverwrite() {
        User winner = new User("new@example.com", "먼저 저장한 이름", UserStatus.PENDING, null);
        when(users.findByEmail("new@example.com")).thenReturn(Optional.empty()).thenReturn(Optional.of(winner));
        when(users.insertPendingIfAbsent("new@example.com", "다른 이름")).thenReturn(0);

        assertSame(winner, service.resolveUser("new@example.com", "다른 이름"));
        assertEquals("먼저 저장한 이름", winner.getName());
    }

    // 신규 이름이 없거나 길이 제한을 넘으면 저장 없이 name 필드 오류 반환
    @Test
    void invalidNewNameReturnsFieldErrorWithoutWritingUser() {
        when(users.findByEmail("new@example.com")).thenReturn(Optional.empty());
        for (String name : new String[]{null, "", "   ", "가".repeat(101)}) {
            var error = assertThrows(BusinessException.class,
                    () -> service.resolveUser("new@example.com", name));
            assertEquals(ErrorCode.VALIDATION_ERROR, error.getErrorCode());
            var response = new GlobalExceptionHandler().handleBusinessException(error);
            assertNotNull(response.getBody());
            assertEquals("name", response.getBody().fieldErrors().getFirst().field());
        }
        verify(users, never()).insertPendingIfAbsent(anyString(), anyString());
    }

    // 신규 사용자 이름은 최대 길이인 100자까지 허용
    @Test
    void acceptsNameAtMaximumLength() {
        String name = "가".repeat(100);
        when(users.findByEmail("new@example.com")).thenReturn(Optional.empty()).thenReturn(Optional.of(
                new User("new@example.com", name, UserStatus.PENDING, null)));
        assertEquals(name, service.resolveUser("new@example.com", name).getName());
        verify(users).insertPendingIfAbsent("new@example.com", name);
    }
}

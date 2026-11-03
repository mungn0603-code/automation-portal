package com.team1.portal.domain.auth.service;

import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

import java.util.List;
import java.util.Locale;

// 인증 방식과 무관한 사용자 처리. 인증 성공 후 검증된 이메일과 이름을 전달받음
@Service
@RequiredArgsConstructor
public class LoginUserService {
    private final UserRepository userRepository;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public User resolveUser(String email, String name) {
        String normalizedEmail = email.strip().toLowerCase(Locale.ROOT);
        User user = userRepository.findByEmail(normalizedEmail).orElse(null);
        if (user == null) {
            String normalizedName = name == null ? "" : name.strip();
            if (normalizedName.isEmpty() || normalizedName.length() > 100) {
                throw new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(
                        new ErrorResponse.FieldError("name", "최초 로그인 시 이름을 1~100자로 입력해 주세요.")
                ));
            }
            userRepository.insertPendingIfAbsent(normalizedEmail, normalizedName);
            // 다른 요청이 먼저 생성했어도 READ_COMMITTED에서 새 조회로 그 계정을 재사용
            user = userRepository.findByEmail(normalizedEmail).orElseThrow(
                    () -> new IllegalStateException("로그인 사용자를 생성한 뒤 조회할 수 없습니다.")
            );
        }
        if (user.getStatus() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        return user;
    }
}

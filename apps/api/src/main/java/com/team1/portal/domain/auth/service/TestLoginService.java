package com.team1.portal.domain.auth.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.dto.TestLoginRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TestLoginService {
    private final TestLoginAuthenticator authenticator;
    private final LoginUserService loginUserService;
    private final AuthUserService authUserService;

    // 인증이 먼저 성공해야 계정을 조회·생성. 지연 관계는 트랜잭션 안에서 DTO로 변환
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuthResponse login(TestLoginRequest request) {
        authenticator.verify(request.password());
        var user = loginUserService.resolveUser(request.email(), request.name());
        return authUserService.toResponse(user);
    }
}

package com.team1.portal.domain.auth.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.dto.TestLoginRequest;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRoleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class TestLoginService {
    private final TestLoginAuthenticator authenticator;
    private final LoginUserService loginUserService;
    private final UserAreaRepository userAreaRepository;
    private final UserRoleRepository userRoleRepository;

    // 인증이 먼저 성공해야 계정을 조회·생성. 지연 관계는 트랜잭션 안에서 DTO로 변환
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuthResponse login(TestLoginRequest request) {
        authenticator.verify(request.password());
        var user = loginUserService.resolveUser(request.email(), request.name());
        var areas = user.getStatus() == UserStatus.PENDING ? List.<AuthResponse.AreaInfo>of()
                : userAreaRepository.findAllByUser_Id(user.getId()).stream()
                .map(link -> new AuthResponse.AreaInfo(
                        link.getArea().getId().toString(), link.getArea().getName()))
                .toList();
        var roles = user.getStatus() == UserStatus.PENDING ? List.<AuthResponse.RoleInfo>of()
                : userRoleRepository.findAllByUser_Id(user.getId()).stream()
                .map(role -> new AuthResponse.RoleInfo(role.getRole(), role.getScopeType(),
                        role.getLeaderType(), role.getViewerTargetRole(), orgInfo(role.getOrgUnit())))
                .toList();
        return new AuthResponse(new AuthResponse.UserInfo(user.getId().toString(), user.getEmail(),
                user.getName(), user.getStatus(), orgInfo(user.getOrgUnit()), areas, roles));
    }

    private AuthResponse.OrgUnitInfo orgInfo(OrgUnit org) {
        return org == null ? null : new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
    }
}

package com.team1.portal.domain.auth.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.user.repository.UserRoleRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

// 로그인·현재 사용자 조회에서 같은 응답 구조를 사용
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AuthUserService {
    private final UserRepository userRepository;
    private final UserAreaRepository userAreaRepository;
    private final UserRoleRepository userRoleRepository;

    public AuthResponse currentUser(Long userId) {
        var user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.UNAUTHENTICATED));
        if (user.getStatus() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        return toResponse(user);
    }

    // 지연 관계는 트랜잭션 안에서 DTO로 변환. 승인 대기는 영역·역할 숨김
    public AuthResponse toResponse(User user) {
        var areas = user.getStatus() == UserStatus.PENDING ? List.<AuthResponse.AreaInfo>of()
                : userAreaRepository.findAllByUser_Id(user.getId()).stream()
                .map(link -> new AuthResponse.AreaInfo(
                        link.getArea().getId().toString(), link.getArea().getName(),
                        link.getArea().isAllowCrossAreaView()))
                .toList();
        var roles = user.getStatus() == UserStatus.PENDING ? List.<AuthResponse.RoleInfo>of()
                : userRoleRepository.findAllByUser_Id(user.getId()).stream()
                .map(role -> new AuthResponse.RoleInfo(role.getRole(), role.getScopeType(),
                        role.getLeaderType(), role.getViewerTargetRole(), orgInfo(role.getOrgUnit()),
                        role.getArea() == null ? null : new AuthResponse.AreaInfo(
                                role.getArea().getId().toString(), role.getArea().getName(),
                                role.getArea().isAllowCrossAreaView())))
                .toList();
        return new AuthResponse(new AuthResponse.UserInfo(user.getId().toString(), user.getEmail(),
                user.getName(), user.getStatus(), orgInfo(user.getOrgUnit()), areas, roles));
    }

    private AuthResponse.OrgUnitInfo orgInfo(OrgUnit org) {
        return org == null ? null : new AuthResponse.OrgUnitInfo(org.getId().toString(), org.getName());
    }
}

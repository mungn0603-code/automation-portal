package com.team1.portal.domain.user.repository;

import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface UserRoleRepository extends JpaRepository<UserRole, Long> {
    List<UserRole> findAllByUser_Id(Long userId);

    // 같은 사용자에게 같은 역할·범위·조직 조합이 이미 있는지 확인
    boolean existsByUser_IdAndRoleAndScopeTypeAndOrgUnit_Id(
            Long userId,
            UserRoleType role,
            RoleScopeType scopeType,
            Long orgUnitId
    );
}

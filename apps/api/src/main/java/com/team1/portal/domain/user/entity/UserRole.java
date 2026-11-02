package com.team1.portal.domain.user.entity;

import com.team1.portal.domain.organization.entity.OrgUnit;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "user_roles")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserRole {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false) // 필요한 시점에 조회
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserRoleType role;

    @Enumerated(EnumType.STRING)
    @Column(name = "scope_type", nullable = false, length = 20)
    private RoleScopeType scopeType;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "org_unit_id")
    private OrgUnit orgUnit;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    private void onCreate() {
        createdAt = Instant.now();
    }

    // 역할과 적용 범위 조합을 확인한 뒤 생성
    public UserRole(
            User user,
            UserRoleType role,
            RoleScopeType scopeType,
            OrgUnit orgUnit
    ) {
        if (user == null || role == null || scopeType == null) {
            throw new IllegalArgumentException(
                    "사용자, 역할, 범위는 필수입니다."
            );
        }

        // 전체 범위면 조직 없음, 조직 범위면 조직 필수
        if ((scopeType == RoleScopeType.ALL && orgUnit != null)
                || (scopeType == RoleScopeType.ORG_UNIT && orgUnit == null)) {
            throw new IllegalArgumentException(
                    "역할 범위와 조직 지정이 일치하지 않습니다."
            );
        }

        // 관리자는 전체 범위, 담당자·리더는 조직 범위만 허용
        if ((role == UserRoleType.ADMIN && scopeType != RoleScopeType.ALL)
                || ((role == UserRoleType.ASSIGNEE
                || role == UserRoleType.LEADER)
                && scopeType != RoleScopeType.ORG_UNIT)) {
            throw new IllegalArgumentException(
                    "해당 역할에 허용되지 않는 범위입니다."
            );
        }

        this.user = user;
        this.role = role;
        this.scopeType = scopeType;
        this.orgUnit = orgUnit;
    }
}

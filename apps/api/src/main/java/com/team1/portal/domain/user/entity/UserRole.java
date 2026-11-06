package com.team1.portal.domain.user.entity;

import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.entity.Area;
import jakarta.persistence.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@EntityListeners(AuditingEntityListener.class)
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

    @Enumerated(EnumType.STRING)
    @Column(name = "leader_type", length = 20)
    private LeaderType leaderType;

    @Enumerated(EnumType.STRING)
    @Column(name = "viewer_target_role", length = 20)
    private ViewerTargetRole viewerTargetRole;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "area_id")
    private Area area;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // 역할과 적용 범위 조합을 확인한 뒤 생성
    public UserRole(
            User user,
            UserRoleType role,
            RoleScopeType scopeType,
            OrgUnit orgUnit,
            LeaderType leaderType,
            ViewerTargetRole viewerTargetRole
    ) {
        this(user, role, scopeType, orgUnit, leaderType, viewerTargetRole, null);
    }

    // 영역 리더의 지정 영역을 사용자 공통 영역과 분리하여 저장
    public UserRole(
            User user, // 역할을 부여할 사용자
            UserRoleType role, // 실제 역할
            RoleScopeType scopeType, // 조직 범위 유형
            OrgUnit orgUnit, // 역할 적용 조직
            LeaderType leaderType, // 리더 유형
            ViewerTargetRole viewerTargetRole, // 열람 전용 화면 유형
            Area area // 영역 리더만 필수로 지정하는 영역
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

        // 리더·열람 전용에 필요한 구분만 허용. 다른 역할에는 지정 불가
        if ((role == UserRoleType.LEADER) != (leaderType != null)
                || (role == UserRoleType.VIEWER) != (viewerTargetRole != null)) {
            throw new IllegalArgumentException("역할에 맞는 리더 유형·열람 대상을 지정해 주세요.");
        }

        if ((role == UserRoleType.LEADER && leaderType == LeaderType.AREA) != (area != null)) {
            throw new IllegalArgumentException("영역 리더만 지정 영역을 필수로 가져야 합니다.");
        }
        this.area = area;
        this.leaderType = leaderType;
        this.viewerTargetRole = viewerTargetRole;
        this.user = user;
        this.role = role;
        this.scopeType = scopeType;
        this.orgUnit = orgUnit;
    }
}

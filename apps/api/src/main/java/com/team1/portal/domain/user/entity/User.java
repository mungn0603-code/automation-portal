package com.team1.portal.domain.user.entity;

import com.team1.portal.domain.organization.entity.OrgUnit;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "users")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY) // 필요한 시점에 조회
    @JoinColumn(name = "org_unit_id")
    private OrgUnit orgUnit;

    @Column(nullable = false, unique = true, length = 255)
    private String email;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserStatus status = UserStatus.PENDING;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    private void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    private void onUpdate() {
        updatedAt = Instant.now();
    }

    // 사용자 생성에 필요한 값 전달. 신규 로그인은 PENDING, 시드는 지정된 상태 사용
    // createdAt, updatedAt은 @PrePersist로 전달
    public User(
            String email,
            String name,
            UserStatus status,
            OrgUnit orgUnit
    ) {
        this.email = email.strip().toLowerCase(java.util.Locale.ROOT);
        this.name = name.strip();
        this.status = status;
        this.orgUnit = orgUnit;
    }

    // 원본 시드의 계정 정보를 기존 사용자 ID를 유지한 채 반영
    public void applySeedData(
            String name, // 원본 이름
            UserStatus status, // 원본 계정 상태
            OrgUnit orgUnit // 원본 소속 조직
    ) {
        this.name = name;
        this.status = status;
        this.orgUnit = orgUnit;
    }
}

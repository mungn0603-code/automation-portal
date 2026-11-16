package com.team1.portal.domain.user.entity;

import com.team1.portal.domain.organization.entity.OrgUnit;
import jakarta.persistence.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@EntityListeners(AuditingEntityListener.class)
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

    @Version
    private long version;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // 사용자 생성에 필요한 값 전달. 신규 로그인은 PENDING, 시드는 지정된 상태 사용
    // createdAt, updatedAt은 공통 Clock을 사용하는 JPA Auditing으로 기록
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

    // 서비스에서 권한·버전·참조 설정 검사를 마친 승인 대기 계정을 활성화한다.
    public void approve(OrgUnit orgUnit) {
        if (status != UserStatus.PENDING) {
            throw new IllegalStateException("승인 대기 사용자만 승인할 수 있습니다.");
        }
        this.orgUnit = orgUnit;
        status = UserStatus.ACTIVE;
    }

    // 관리자가 기존 계정의 소속·활성 상태를 변경하며 가입 승인은 별도 처리한다.
    public void changeSettings(OrgUnit orgUnit, UserStatus status) {
        if (this.status == UserStatus.PENDING || status == UserStatus.PENDING) {
            throw new IllegalStateException("기존 계정의 활성 상태만 변경할 수 있습니다.");
        }
        this.orgUnit = orgUnit;
        this.status = status;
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

package com.team1.portal.domain.audit.entity;

import com.team1.portal.domain.user.entity.User;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "audit_logs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuditLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "actor_id", updatable = false)
    private User actor;

    @Column(nullable = false, updatable = false, length = 50)
    private String action;

    @Column(name = "target_type", nullable = false, updatable = false, length = 50)
    private String targetType;

    @Column(name = "target_id", nullable = false, updatable = false)
    private Long targetId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_data", updatable = false, columnDefinition = "jsonb")
    private String beforeData;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_data", updatable = false, columnDefinition = "jsonb")
    private String afterData;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // 변경과 같은 트랜잭션에서 실제 처리자와 대상·전후 값을 기존 감사 저장소에 기록
    public AuditLog(
            User actor, // 실제 인증 사용자
            String action, // 변경 종류
            String targetType, // 대상 종류
            Long targetId, // 대상 ID
            String beforeData, // 변경 전 JSON
            String afterData, // 변경 후 JSON과 역할·사유·처리 결과
            Instant createdAt // 서버 처리 시각
    ) {
        this.actor = Objects.requireNonNull(actor);
        this.action = Objects.requireNonNull(action);
        this.targetType = Objects.requireNonNull(targetType);
        this.targetId = Objects.requireNonNull(targetId);
        this.beforeData = beforeData;
        this.afterData = afterData;
        this.createdAt = Objects.requireNonNull(createdAt);
    }
}

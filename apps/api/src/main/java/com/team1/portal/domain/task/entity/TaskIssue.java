package com.team1.portal.domain.task.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "task_issues")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TaskIssue {
    public enum Type {
        SCHEDULE_MISMATCH,
        TEMPLATE_MISMATCH
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "task_id", nullable = false, updatable = false)
    private Task task;

    @Enumerated(EnumType.STRING)
    @Column(name = "issue_type", nullable = false, updatable = false, length = 30)
    private Type issueType;

    @Column(name = "detected_schedule_revision", nullable = false, updatable = false)
    private int detectedScheduleRevision;

    @Column(name = "detected_template_revision", nullable = false, updatable = false)
    private int detectedTemplateRevision;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false, columnDefinition = "jsonb")
    private String details;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "resolved_by")
    private Long resolvedBy;

    @Column(name = "resolution_note", columnDefinition = "text")
    private String resolutionNote;

    // 완료 스냅샷은 덮어쓰지 않고 현재 개정의 일정 불일치 근거만 기존 저장소에 추가
    public TaskIssue(
            Task task, // 원래 스냅샷을 유지할 완료 업무
            String details, // 원래 완료·현재 계산값의 JSON 객체
            Instant createdAt // 서버 기록 시각
    ) {
        this(task, Type.SCHEDULE_MISMATCH, details, createdAt);
    }

    // 변경 원인별 불일치 종류를 구분하고 당시 일정·템플릿 개정을 보존
    public TaskIssue(
            Task task, // 원형을 보존할 완료 업무
            Type issueType, // 일정 변경 또는 템플릿 변경
            String details, // 원래 완료와 현재 계산값의 JSON
            Instant createdAt // 서버 기록 시각
    ) {
        if (task.isSuperseded() || (!"DONE".equals(task.getStatus()) && !"REVIEWED".equals(task.getStatus()))) {
            throw new IllegalArgumentException("현재 완료 업무의 불일치만 기록할 수 있습니다.");
        }
        this.task = task;
        this.issueType = Objects.requireNonNull(issueType);
        detectedScheduleRevision = task.getCourse().getScheduleRevision();
        detectedTemplateRevision = task.getTemplate().getRevision();
        this.details = Objects.requireNonNull(details);
        this.createdAt = Objects.requireNonNull(createdAt);
    }

    // 최초 해결자·시각·메모만 기록하며 원래 업무와 발견 근거는 변경하지 않는다.
    public boolean resolve(long actorId, String note, Instant resolvedAt) {
        if (this.resolvedAt != null) {
            return false;
        }
        if (actorId <= 0) {
            throw new IllegalArgumentException("해결 사용자 ID는 양수여야 합니다.");
        }
        this.resolvedAt = Objects.requireNonNull(resolvedAt);
        resolvedBy = actorId;
        resolutionNote = note;
        return true;
    }
}

package com.team1.portal.domain.task.entity;

import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.user.entity.UserRoleType;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "task_action_logs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TaskAction {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "task_id", nullable = false)
    private Long taskId;

    @Column(name = "actor_id", nullable = false)
    private Long actorId;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_role", nullable = false, length = 20)
    private UserRoleType actorRole;

    @Column(nullable = false, length = 30)
    private String action;

    @Column(columnDefinition = "text")
    private String memo;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "task_snapshot", columnDefinition = "jsonb")
    private String taskSnapshot;

    @Column(name = "request_id", unique = true)
    private UUID requestId;

    @Column(name = "request_version")
    private Long requestVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // 완료 직전 업무 스냅샷과 실제 처리 역할·시각·요청 원문을 보존
    public TaskAction(
            Long taskId, // 완료 대상 업무
            Long actorId, // 서버에서 확인한 실제 처리자
            UserRoleType actorRole, // 완료를 허용한 실제 역할
            CompleteTaskRequest request, // 정규화된 완료 요청
            String snapshot, // 당시 업무·날짜·마감 보정 정보
            Instant createdAt // 업무 처리에 사용하는 Clock의 시각
    ) {
        this.taskId = taskId;
        this.actorId = actorId;
        this.actorRole = actorRole;
        action = "COMPLETE";
        memo = request.memo();
        taskSnapshot = snapshot;
        requestId = request.requestId();
        requestVersion = request.version();
        this.createdAt = createdAt;
    }

    // 확인 처리의 실제 역할·시각과 최초 요청 내용을 보존
    public static TaskAction review(
            Long taskId, // 확인 대상 업무
            Long actorId, // 서버에서 확인한 실제 처리자
            UserRoleType actorRole, // 허용 범위 리더 또는 관리자
            ReviewTaskRequest request, // 정규화된 확인 요청
            Instant createdAt // 서버 Clock의 실제 확인 시각
    ) {
        var action = new TaskAction();
        action.taskId = taskId;
        action.actorId = actorId;
        action.actorRole = actorRole;
        action.action = "REVIEW";
        action.memo = request.memo();
        action.requestId = request.requestId();
        action.requestVersion = request.version();
        action.createdAt = createdAt;
        return action;
    }

    // 완료 등 다른 작업의 UUID와 구분하고 최초 확인 요청 내용과 비교
    public boolean matchesReview(Long taskId, Long actorId, ReviewTaskRequest request) {
        return "REVIEW".equals(action) && Objects.equals(this.taskId, taskId)
                && Objects.equals(this.actorId, actorId) && Objects.equals(requestVersion, request.version())
                && Objects.equals(memo, request.memo());
    }

    // 같은 사용자의 대상·작업·버전·정규화 메모가 일치하는 재전송인지 확인
    public boolean matchesCompletion(Long taskId, Long actorId, CompleteTaskRequest request) {
        return "COMPLETE".equals(action) && Objects.equals(this.taskId, taskId)
                && Objects.equals(this.actorId, actorId) && Objects.equals(requestVersion, request.version())
                && Objects.equals(memo, request.memo());
    }
}

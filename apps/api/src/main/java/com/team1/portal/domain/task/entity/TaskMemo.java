package com.team1.portal.domain.task.entity;

import com.team1.portal.domain.task.dto.CreateTaskMemoRequest;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "task_memos")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TaskMemo {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "task_id", nullable = false)
    private Long taskId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "actor_id", nullable = false)
    private User actor;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_role", nullable = false, length = 20)
    private UserRoleType actorRole;

    @Column(nullable = false, length = 2000)
    private String content;

    @Column(name = "request_id", nullable = false, unique = true)
    private UUID requestId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // 업무 상태와 분리해 작성 당시 사용자·역할·내용·시각을 보존
    public TaskMemo(
            Long taskId, // 상시 업무 ID
            User actor, // 서버 인증으로 확인한 작성자
            UserRoleType actorRole, // 작성 권한을 허용한 역할
            CreateTaskMemoRequest request, // 정규화된 요청
            Instant createdAt // 서버가 기록한 시각
    ) {
        this.taskId = taskId;
        this.actor = actor;
        this.actorRole = actorRole;
        this.content = request.content();
        this.requestId = request.requestId();
        this.createdAt = createdAt;
    }

    // UUID가 같아도 대상·작성자·내용이 달라지면 재전송이 아님
    public boolean matches(
            Long taskId, // 재전송 대상 업무
            Long actorId, // 현재 요청 사용자
            CreateTaskMemoRequest request // 비교할 정규화 요청
    ) {
        return this.taskId.equals(taskId) && actor.getId().equals(actorId)
                && content.equals(request.content());
    }
}

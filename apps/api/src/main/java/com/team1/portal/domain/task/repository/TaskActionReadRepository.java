package com.team1.portal.domain.task.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class TaskActionReadRepository {
    private final NamedParameterJdbcTemplate jdbc;

    // 현재 유효한 완료·확인 이력만 페이지 단위로 읽고 취소된 원본은 제외
    public List<CurrentAction> findCurrentActions(Collection<Long> taskIds) {
        if (taskIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                SELECT a.id, a.task_id, a.action, a.actor_id, u.name, a.created_at
                FROM task_action_logs a
                JOIN users u ON u.id = a.actor_id
                WHERE a.task_id IN (:taskIds)
                  AND a.action IN ('COMPLETE', 'REVIEW')
                  AND NOT EXISTS (
                      SELECT 1 FROM task_action_logs cancellation
                      WHERE cancellation.task_id = a.task_id
                        AND cancellation.target_action_log_id = a.id
                        AND ((a.action = 'COMPLETE' AND cancellation.action = 'CANCEL_COMPLETION')
                          OR (a.action = 'REVIEW' AND cancellation.action = 'CANCEL_REVIEW'))
                  )
                ORDER BY a.created_at DESC, a.id DESC
                """, new MapSqlParameterSource("taskIds", taskIds), (row, index) -> new CurrentAction(
                row.getLong("id"), row.getLong("task_id"), row.getString("action"),
                row.getLong("actor_id"), row.getString("name"), row.getTimestamp("created_at").toInstant()
        ));
    }

    public record CurrentAction(
            long id, // 현재 유효한 처리 이력 ID
            long taskId, // 대상 할 일 ID
            String action, // COMPLETE 또는 REVIEW
            long actorId, // 실제 처리 사용자 ID
            String actorName, // 처리 사용자의 현재 이름
            Instant createdAt // 실제 처리 시각
    ) {
    }
}

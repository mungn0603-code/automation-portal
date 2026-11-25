package com.team1.portal.domain.messenger.repository;

import com.team1.portal.domain.task.entity.TaskIssue;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class SupervisorDigestRepository {
    private final NamedParameterJdbcTemplate jdbc;

    // 조직 리더는 해당 조직, 영역 리더는 지정 영역의 업무를 받는다. 겹치는 역할은 한 번만 센다.
    public List<LeaderTask> findLeaderTasks(LocalDate lastDueDate) {
        return jdbc.query("""
                SELECT DISTINCT u.id AS recipient_id, u.name AS recipient_name,
                       t.id AS task_id, c.id AS course_id, c.name AS course_name,
                       t.title_snapshot AS task_title, t.due_date
                FROM tasks t
                JOIN courses c ON c.id = t.course_id
                JOIN businesses b ON b.id = c.business_id
                JOIN user_roles r ON r.role = 'LEADER' AND (
                    (r.leader_type = 'ORG_UNIT' AND r.org_unit_id = c.org_unit_id)
                    OR (r.leader_type = 'AREA' AND r.area_id = t.area_id)
                )
                JOIN users u ON u.id = r.user_id
                WHERE c.deleted_at IS NULL AND b.is_active AND u.status = 'ACTIVE'
                  AND t.status = 'TODO' AND NOT t.is_superseded
                  AND t.reference_type_snapshot <> 'ALWAYS' AND t.due_date <= :lastDueDate
                ORDER BY recipient_id, due_date, task_id
                """, Map.of("lastDueDate", lastDueDate), (row, index) -> new LeaderTask(
                row.getLong("recipient_id"),
                row.getString("recipient_name"),
                row.getLong("task_id"),
                row.getLong("course_id"),
                row.getString("course_name"),
                row.getString("task_title"),
                row.getObject("due_date", LocalDate.class)
        ));
    }

    // 여러 역할이 있는 사용자도 관리자 수신자 목록에는 한 번만 포함한다.
    public List<Recipient> findAdmins() {
        return jdbc.query("""
                SELECT u.id, u.name FROM users u
                WHERE u.status = 'ACTIVE' AND EXISTS (
                    SELECT 1 FROM user_roles r WHERE r.user_id = u.id AND r.role = 'ADMIN'
                )
                ORDER BY u.id
                """, Map.of(), (row, index) -> new Recipient(row.getLong("id"), row.getString("name")));
    }

    // 미해결 불일치는 실제 확인 처리 범위의 관리자와 리더에게만 제공한다.
    public List<IssueNotice> findOpenIssues() {
        return jdbc.query("""
                SELECT DISTINCT u.id AS recipient_id, u.name AS recipient_name,
                       i.id AS issue_id, i.issue_type, c.name AS course_name,
                       t.title_snapshot AS task_title
                FROM task_issues i
                JOIN tasks t ON t.id = i.task_id
                JOIN courses c ON c.id = t.course_id
                JOIN businesses b ON b.id = c.business_id
                JOIN org_units o ON o.id = c.org_unit_id
                JOIN user_roles r ON r.role = 'ADMIN' OR (r.role = 'LEADER' AND (
                    o.is_closed
                    OR (r.leader_type = 'ORG_UNIT' AND r.org_unit_id = c.org_unit_id)
                    OR (r.leader_type = 'AREA' AND r.area_id = t.area_id)
                ))
                JOIN users u ON u.id = r.user_id
                WHERE i.resolved_at IS NULL AND NOT t.is_superseded
                  AND t.status IN ('DONE', 'REVIEWED')
                  AND c.deleted_at IS NULL AND b.is_active AND u.status = 'ACTIVE'
                ORDER BY recipient_id, issue_id
                """, Map.of(), (row, index) -> new IssueNotice(
                new Recipient(row.getLong("recipient_id"), row.getString("recipient_name")),
                row.getLong("issue_id"),
                TaskIssue.Type.valueOf(row.getString("issue_type")),
                row.getString("course_name"),
                row.getString("task_title")
        ));
    }

    public record IssueNotice(
            Recipient recipient, // 실제 확인을 처리할 수 있는 수신자
            long issueId, // 같은 업무의 서로 다른 불일치 기록을 구분하는 ID
            TaskIssue.Type type, // 일정 또는 템플릿 변경
            String courseName, // 과정 표시 이름
            String title // 완료 업무의 당시 표시 제목
    ) {
    }

    public record LeaderTask(
            long recipientId, // 리더 수신자 ID
            String recipientName, // 채널 메시지에 표시할 수신자 이름
            long taskId, // 현재 할 일 ID
            long courseId, // 같은 이름의 과정을 구분할 과정 ID
            String courseName, // 과정 표시 이름
            String title, // 업무 스냅샷 제목
            LocalDate dueDate // 보정된 마감일
    ) {
    }

    public record Recipient(
            long id, // 수신자 ID
            String name // 채널 메시지에 표시할 이름
    ) {
    }
}

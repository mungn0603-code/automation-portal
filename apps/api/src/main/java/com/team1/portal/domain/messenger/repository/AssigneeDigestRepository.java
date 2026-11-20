package com.team1.portal.domain.messenger.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class AssigneeDigestRepository {
    private final NamedParameterJdbcTemplate jdbc;

    // 현재 과정·영역에 배정된 활성 담당자의 마감 있는 미완료 업무를 날짜순으로 조회한다.
    public List<AssignedTask> findDueThrough(LocalDate lastDueDate) {
        return jdbc.query("""
                SELECT u.id AS recipient_id, u.name AS recipient_name,
                       t.id AS task_id, c.name AS course_name, t.title_snapshot AS task_title, t.due_date
                FROM tasks t
                JOIN courses c ON c.id = t.course_id
                JOIN businesses b ON b.id = c.business_id
                JOIN course_assignees ca ON ca.course_id = t.course_id AND ca.area_id = t.area_id
                JOIN users u ON u.id = ca.user_id
                WHERE c.deleted_at IS NULL AND b.is_active AND u.status = 'ACTIVE'
                  AND t.status = 'TODO' AND NOT t.is_superseded
                  AND t.reference_type_snapshot <> 'ALWAYS' AND t.due_date <= :lastDueDate
                  AND EXISTS (
                      SELECT 1 FROM user_roles r
                      WHERE r.user_id = u.id AND r.role = 'ASSIGNEE' AND r.org_unit_id = c.org_unit_id
                  )
                ORDER BY u.id, t.due_date, t.id
                """, Map.of("lastDueDate", lastDueDate), (result, row) -> new AssignedTask(
                result.getLong("recipient_id"),
                result.getString("recipient_name"),
                result.getLong("task_id"),
                result.getString("course_name"),
                result.getString("task_title"),
                result.getObject("due_date", LocalDate.class)
        ));
    }

    public record AssignedTask(
            long recipientId, // 현재 배정 담당자
            String recipientName, // 채널 메시지에 표시할 이름
            long taskId, // 현재 업무 식별자
            String courseName, // 업무가 속한 과정
            String title, // 업무 스냅샷 제목
            LocalDate dueDate // 휴일 보정이 반영된 마감일
    ) {
    }
}

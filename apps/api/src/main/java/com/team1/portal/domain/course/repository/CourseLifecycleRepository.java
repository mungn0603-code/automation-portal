package com.team1.portal.domain.course.repository;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class CourseLifecycleRepository {
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;

    // 취소된 처리·대체 업무도 포함해 이력이 하나라도 있으면 실제 삭제를 막는다.
    public boolean hasProcessingHistory(long courseId) {
        entityManager.flush();
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM tasks t WHERE t.course_id = ? AND (
                        t.status <> 'TODO'
                        OR EXISTS (SELECT 1 FROM task_action_logs a WHERE a.task_id = t.id)
                        OR EXISTS (SELECT 1 FROM task_memos m WHERE m.task_id = t.id)
                    )
                )
                """, Boolean.class, courseId));
    }

    // 처리 이력이 없음을 확인한 과정의 업무 연결·불일치·현재 배정만 외래 키 순서로 제거한다.
    public void deleteUnprocessedChildren(long courseId) {
        jdbc.update("DELETE FROM task_documents WHERE task_id IN (SELECT id FROM tasks WHERE course_id = ?)",
                courseId);
        jdbc.update("DELETE FROM task_tags WHERE task_id IN (SELECT id FROM tasks WHERE course_id = ?)",
                courseId);
        jdbc.update("DELETE FROM task_issues WHERE task_id IN (SELECT id FROM tasks WHERE course_id = ?)",
                courseId);
        jdbc.update("DELETE FROM tasks WHERE course_id = ?", courseId);
        jdbc.update("DELETE FROM course_assignees WHERE course_id = ?", courseId);
        // JDBC 일괄 삭제로 사라진 배정·업무가 이후 JPA 과정 삭제의 참조 검사에 남지 않도록 비운다.
        entityManager.clear();
    }
}

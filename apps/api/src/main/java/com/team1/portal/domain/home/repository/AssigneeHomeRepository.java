package com.team1.portal.domain.home.repository;

import com.team1.portal.domain.task.entity.Task;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class AssigneeHomeRepository {
    private final EntityManager em;

    // 업무 본문 전체를 적재하지 않고 권한 범위의 과정·마감·상태별 집계를 조회한다.
    public List<TaskGroup> aggregate(Specification<Task> authorizedFilter) {
        var cb = em.getCriteriaBuilder();
        var query = cb.createQuery(TaskGroup.class);
        var task = query.from(Task.class);
        var courseId = task.get("course").get("id");
        var dueDate = task.<LocalDate>get("dueDate");
        var status = task.<String>get("status");
        query.select(cb.construct(TaskGroup.class, courseId, dueDate, status,
                        cb.count(task), cb.min(task.<Long>get("id"))))
                .where(authorizedFilter.toPredicate(task, query, cb))
                .groupBy(courseId, dueDate, status);
        return em.createQuery(query).getResultList();
    }

    public record TaskGroup(
            long courseId, // 집계한 과정

            LocalDate dueDate, // 최종 마감일, 미지정이면 null

            String status, // TODO / DONE / REVIEWED

            long count, // 같은 과정·마감·상태 업무 수

            long firstTaskId // 같은 그룹의 최소 ID, 다음 업무 동률 해소
    ) {
    }
}

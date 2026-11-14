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
public class LeaderHomeRepository {
    private final EntityManager em;

    // 권한을 적용한 TODO를 영역·마감별로 집계하며 공동 담당자 조인을 만들지 않는다.
    public List<DeadlineGroup> aggregate(Specification<Task> authorizedTodo) {
        var cb = em.getCriteriaBuilder();
        var query = cb.createQuery(DeadlineGroup.class);
        var task = query.from(Task.class);
        var areaId = task.get("area").get("id");
        var areaName = task.get("area").get("name");
        var dueDate = task.<LocalDate>get("dueDate");
        query.select(cb.construct(DeadlineGroup.class, areaId, areaName, dueDate, cb.count(task)))
                .where(authorizedTodo.toPredicate(task, query, cb))
                .groupBy(areaId, areaName, dueDate);
        return em.createQuery(query).getResultList();
    }

    public record DeadlineGroup(
            long areaId, // 집계 영역

            String areaName, // 현재 영역 이름

            LocalDate dueDate, // 최종 마감, 미지정이면 null

            long count // 영역·마감이 같은 TODO 수
    ) {
    }
}

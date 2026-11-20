package com.team1.portal.domain.home.repository;

import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import jakarta.persistence.criteria.*;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.Instant;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class LeaderHomeRepository {
    private final EntityManager em;

    // 알림 대상의 기한 지남·임박 건수를 영역별 한 행으로 집계한다.
    public List<AreaDeadlineCounts> aggregate(Specification<Task> authorizedAlerts, LocalDate today) {
        var cb = em.getCriteriaBuilder();
        var query = cb.createQuery(AreaDeadlineCounts.class);
        var task = query.from(Task.class);
        var areaId = task.get("area").get("id");
        var areaName = task.get("area").get("name");
        var overdue = cb.<Long>selectCase()
                .when(cb.lessThan(task.<LocalDate>get("dueDate"), today), 1L)
                .otherwise(0L);
        query.select(cb.construct(AreaDeadlineCounts.class, areaId, areaName, cb.sum(overdue), cb.count(task)))
                .where(authorizedAlerts.toPredicate(task, query, cb))
                .groupBy(areaId, areaName)
                .orderBy(cb.asc(areaId));
        return em.createQuery(query).getResultList();
    }

    // 업무가 없는 과정도 포함할 수 있도록 선택 사업의 과정 메타데이터를 조회한다.
    public List<Course> courses(long businessId) {
        return em.createQuery("""
                select c from Course c join fetch c.business join fetch c.orgUnit
                where c.business.id = :businessId and c.deletedAt is null
                order by c.id
                """, Course.class).setParameter("businessId", businessId).getResultList();
    }

    // 비활성 영역의 기존 업무도 누락하지 않도록 전체 영역 메타데이터를 표시순으로 조회한다.
    public List<Area> areas() {
        return em.createQuery("select a from Area a order by a.sortOrder, a.id", Area.class).getResultList();
    }

    // 과정 순서에는 전체 업무 그룹 대신 과정마다 가장 빠른 예정 마감일만 읽는다.
    public List<CourseDeadline> nextDeadlines(Specification<Task> authorizedFilter, LocalDate today) {
        var cb = em.getCriteriaBuilder();
        var query = cb.createQuery(CourseDeadline.class);
        var task = query.from(Task.class);
        var courseId = task.<Long>get("course").get("id");
        var dueDate = task.<LocalDate>get("dueDate");
        query.select(cb.construct(CourseDeadline.class, courseId, cb.least(dueDate)))
                .where(authorizedFilter.toPredicate(task, query, cb),
                        cb.equal(task.get("status"), "TODO"),
                        cb.greaterThanOrEqualTo(dueDate, today))
                .groupBy(courseId);
        return em.createQuery(query).getResultList();
    }

    // 권한을 적용한 업무를 과정·영역·상태·마감별로 집계하고 다음 업무의 동률을 ID로 해소한다.
    public List<ProgressGroup> progress(Specification<Task> authorizedFilter, List<Long> pageCourseIds) {
        var cb = em.getCriteriaBuilder();
        var query = cb.createQuery(ProgressGroup.class);
        var task = query.from(Task.class);
        var courseId = task.get("course").get("id");
        var areaId = task.get("area").get("id");
        var status = task.<String>get("status");
        var dueDate = task.<LocalDate>get("dueDate");
        query.select(cb.construct(ProgressGroup.class, courseId, areaId, status, dueDate,
                        cb.count(task), cb.min(task.<Long>get("id"))))
                .where(authorizedFilter.toPredicate(task, query, cb), courseId.in(pageCourseIds))
                .groupBy(courseId, areaId, status, dueDate);
        return em.createQuery(query).getResultList();
    }

    // 현재 완료 이력의 시각·ID 역순으로 페이지 조회하고 같은 권한 조건으로 전체 건수를 센다.
    public Page<RecordRow> records(Specification<Task> authorizedFilter, int page, int size) {
        var cb = em.getCriteriaBuilder();
        var query = cb.createQuery(RecordRow.class);
        var task = query.from(Task.class);
        var action = query.from(TaskAction.class);
        query.select(cb.construct(RecordRow.class, task, action.get("memo")))
                .where(authorizedFilter.toPredicate(task, query, cb), currentCompletion(task, action, query, cb))
                .orderBy(cb.desc(action.get("createdAt")), cb.desc(action.get("id")));
        var rows = em.createQuery(query).setFirstResult(page * size).setMaxResults(size).getResultList();
        var countQuery = cb.createQuery(Long.class);
        var countTask = countQuery.from(Task.class);
        var countAction = countQuery.from(TaskAction.class);
        countQuery.select(cb.count(countTask)).where(
                authorizedFilter.toPredicate(countTask, countQuery, cb),
                currentCompletion(countTask, countAction, countQuery, cb)
        );
        long total = em.createQuery(countQuery).getSingleResult();
        return new PageImpl<>(rows, PageRequest.of(page, size), total);
    }

    // 취소되지 않은 완료 중 시각·ID가 가장 최신인 한 이력만 현재 기록으로 선택한다.
    private static Predicate currentCompletion(
            Root<Task> task, // 조회 권한을 적용할 업무
            Root<TaskAction> action, // 현재 완료 후보
            CriteriaQuery<?> query, // 목록 또는 건수 쿼리
            CriteriaBuilder cb // 조건 생성기
    ) {
        var cancelled = query.subquery(Long.class);
        var cancellation = cancelled.from(TaskAction.class);
        cancelled.select(cancellation.get("id")).where(
                cb.equal(cancellation.get("taskId"), task.get("id")),
                cb.equal(cancellation.get("targetActionLogId"), action.get("id")),
                cb.equal(cancellation.get("action"), "CANCEL_COMPLETION")
        );
        var newer = query.subquery(Long.class);
        var candidate = newer.from(TaskAction.class);
        var newerCancelled = newer.subquery(Long.class);
        var newerCancellation = newerCancelled.from(TaskAction.class);
        newerCancelled.select(newerCancellation.get("id")).where(
                cb.equal(newerCancellation.get("taskId"), task.get("id")),
                cb.equal(newerCancellation.get("targetActionLogId"), candidate.get("id")),
                cb.equal(newerCancellation.get("action"), "CANCEL_COMPLETION")
        );
        newer.select(candidate.get("id")).where(
                cb.equal(candidate.get("taskId"), task.get("id")),
                cb.equal(candidate.get("action"), "COMPLETE"),
                cb.not(cb.exists(newerCancelled)),
                cb.or(cb.greaterThan(candidate.<Instant>get("createdAt"), action.get("createdAt")),
                        cb.and(cb.equal(candidate.get("createdAt"), action.get("createdAt")),
                                cb.greaterThan(candidate.<Long>get("id"), action.get("id"))))
        );
        return cb.and(
                cb.equal(action.get("taskId"), task.get("id")),
                cb.equal(action.get("action"), "COMPLETE"),
                task.get("status").in("DONE", "REVIEWED"),
                cb.not(cb.exists(cancelled)), cb.not(cb.exists(newer))
        );
    }

    public record CourseDeadline(
            long courseId, // 조회 가능한 과정 ID

            LocalDate dueDate // 과정에서 가장 빠른 오늘 이후 미완료 마감일
    ) {
    }

    public record ProgressGroup(
            long courseId, // 집계 과정

            long areaId, // 집계 영역

            String status, // TODO·DONE·REVIEWED

            LocalDate dueDate, // 최종 마감, 없으면 null

            long count, // 해당 그룹의 업무 수

            long firstTaskId // 마감 동률을 해소할 최소 업무 ID
    ) {
    }

    public record RecordRow(
            Task task, // 현재 완료 업무

            String memo // 현재 유효한 완료 이력의 메모
    ) {
    }

    public record AreaDeadlineCounts(
            long areaId, // 집계 영역

            String areaName, // 현재 영역 이름

            long overdueCount, // 오늘보다 마감일이 빠른 알림 수

            long alertCount // 기한 지남과 임박의 합계
    ) {
    }
}

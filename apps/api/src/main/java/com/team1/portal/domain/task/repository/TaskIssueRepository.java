package com.team1.portal.domain.task.repository;

import com.team1.portal.domain.task.entity.TaskIssue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

public interface TaskIssueRepository extends JpaRepository<TaskIssue, Long>, JpaSpecificationExecutor<TaskIssue> {
    // 목록의 단건 연결을 함께 읽고 필터 적용 후 페이지 건수를 계산한다.
    @Override
    @EntityGraph(attributePaths = {"task", "task.course", "task.course.business", "task.area"})
    Page<TaskIssue> findAll(Specification<TaskIssue> specification, Pageable pageable);

    // 엔티티를 먼저 읽지 않고 과정→업무 잠금 순서에 필요한 업무 ID를 찾는다.
    @Query("select i.task.id from TaskIssue i where i.id = :id")
    Optional<Long> findTaskId(@Param("id") Long id);

    // 과정과 업무 잠금 뒤 해결 처리를 직렬화한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from TaskIssue i where i.id = :id")
    Optional<TaskIssue> findLockedById(@Param("id") Long id);

    // 같은 과정·일정 개정의 기존 불일치를 한 번에 읽어 중복 기록을 방지
    List<TaskIssue> findAllByTask_Course_IdAndIssueTypeAndDetectedScheduleRevision(
            Long courseId, // 이미 잠근 과정
            TaskIssue.Type issueType, // 현재 일정 불일치
            int scheduleRevision // 이번 일정 변경의 개정
    );
}

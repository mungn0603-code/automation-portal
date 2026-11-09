package com.team1.portal.domain.task.repository;

import com.team1.portal.domain.task.entity.TaskMemo;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface TaskMemoRepository extends JpaRepository<TaskMemo, Long> {
    // 재전송의 원본과 현재 작성자 이름 조회
    @EntityGraph(attributePaths = "actor")
    Optional<TaskMemo> findByRequestId(UUID requestId);

    // 동일 작성 시각에도 ID로 순서를 고정하며 작성자를 함께 조회
    @EntityGraph(attributePaths = "actor")
    Page<TaskMemo> findByTaskIdOrderByCreatedAtDescIdDesc(Long taskId, Pageable pageable);
}

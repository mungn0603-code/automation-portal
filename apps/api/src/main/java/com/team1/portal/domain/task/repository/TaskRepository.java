package com.team1.portal.domain.task.repository;

import com.team1.portal.domain.task.entity.Task;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.Optional;

public interface TaskRepository extends JpaRepository<Task, Long>, JpaSpecificationExecutor<Task> {
    // 권한·필터를 먼저 적용하고 응답에 필요한 단일 관계를 함께 조회
    @Override
    @EntityGraph(attributePaths = {"course", "course.orgUnit", "area", "business"})
    Page<Task> findAll(Specification<Task> spec, Pageable pageable);

    // 현재 템플릿을 읽지 않고 저장된 업무 스냅샷과 과정·영역만 조회
    @Override
    @EntityGraph(attributePaths = {"course", "course.orgUnit", "area", "business"})
    Optional<Task> findById(Long id);
}

package com.team1.portal.domain.task.repository;

import com.team1.portal.domain.task.entity.TaskAction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface TaskActionRepository extends JpaRepository<TaskAction, Long> {
    // 다른 사용자·업무에 재사용된 요청도 전역 UUID 기준으로 확인
    Optional<TaskAction> findByRequestId(UUID requestId);
}

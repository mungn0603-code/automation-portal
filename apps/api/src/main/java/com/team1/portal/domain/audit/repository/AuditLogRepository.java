package com.team1.portal.domain.audit.repository;

import com.team1.portal.domain.audit.entity.AuditLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    // 대상·종류로 먼저 제한하고 현재 처리자 이름도 함께 읽어 이력별 추가 조회 방지
    @EntityGraph(attributePaths = "actor")
    Page<AuditLog> findAllByTargetTypeAndTargetIdAndActionIn(
            String targetType, // 조회 대상 종류
            Long targetId, // 조회 대상 ID
            Collection<String> actions, // 응답에 포함할 변경 종류
            Pageable pageable // 시각·ID 내림차순 페이지
    );
}

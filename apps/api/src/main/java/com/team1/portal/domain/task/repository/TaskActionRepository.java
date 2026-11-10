package com.team1.portal.domain.task.repository;

import com.team1.portal.domain.task.entity.TaskAction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TaskActionRepository extends JpaRepository<TaskAction, Long> {
    // 다른 사용자·업무에 재사용된 요청도 전역 UUID 기준으로 확인
    Optional<TaskAction> findByRequestId(UUID requestId);

    // 원본의 역할과 취소 여부를 잠긴 업무 안에서 함께 확인
    @Query("""
            select a from TaskAction a
            where a.taskId = :taskId and a.action = :action
              and not exists (select c.id from TaskAction c where c.taskId = a.taskId
                  and c.targetActionLogId = a.id
                  and ((a.action = 'COMPLETE' and c.action = 'CANCEL_COMPLETION')
                    or (a.action = 'REVIEW' and c.action = 'CANCEL_REVIEW')))
            order by a.createdAt desc, a.id desc
            """)
    List<TaskAction> findCurrent(@Param("taskId") Long taskId, @Param("action") String action);

    // 재전송에도 연결 해제의 원래 처리 역할까지 다시 검사
    List<TaskAction> findAllByCausedByActionLogId(Long causedByActionLogId);
}

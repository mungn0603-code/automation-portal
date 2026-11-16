package com.team1.portal.domain.user.repository;

import lombok.RequiredArgsConstructor;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class UserManagementLock {
    private final JdbcTemplate jdbc;
    private final EntityManager em;

    // 변경을 직렬화하고 현재 계정을 캐시에서 갱신하며 트랜잭션 종료 시 잠금을 해제한다.
    @Transactional(propagation = Propagation.MANDATORY)
    public void acquire(long actorId) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var statement = connection.prepareStatement("SELECT pg_advisory_xact_lock(?, ?)")) {
                statement.setInt(1, 0x55534552); // USER 네임스페이스
                statement.setInt(2, 1); // 사용자 관리 변경의 공통 잠금
                statement.execute();
            }
            return null;
        });
        try {
            var actor = em.find(User.class, actorId);
            if (actor == null) {
                throw new BusinessException(ErrorCode.UNAUTHENTICATED);
            }
            em.refresh(actor);
        } catch (EntityNotFoundException exception) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
    }
}

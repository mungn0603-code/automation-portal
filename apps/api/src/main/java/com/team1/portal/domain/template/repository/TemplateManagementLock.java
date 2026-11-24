package com.team1.portal.domain.template.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class TemplateManagementLock {
    private final JdbcTemplate jdbc;

    // 신규 과정·CSV 적용이 템플릿·휴일 변경 전후의 규칙을 섞어 읽지 않도록 공유 잠금
    public void forGeneration() {
        acquire(false);
    }

    // 대상 과정 목록을 읽기 전에 템플릿·휴일 변경과 신규 업무 생성을 직렬화
    public void forChange() {
        acquire(true);
    }

    // 기존 과정 잠금보다 먼저 획득하고 트랜잭션 종료 시 자동 해제
    private void acquire(boolean exclusive) {
        String sql = exclusive ? "SELECT pg_advisory_xact_lock(?, ?)"
                : "SELECT pg_advisory_xact_lock_shared(?, ?)";
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var statement = connection.prepareStatement(sql)) {
                statement.setInt(1, 0x544D504C); // TMPL 네임스페이스
                statement.setInt(2, 1);
                statement.execute();
            }
            return null;
        });
    }
}

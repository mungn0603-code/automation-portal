package com.team1.portal.domain.integration.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;

@Repository
@RequiredArgsConstructor
public class IntegrationCallLogRepository {
    private final JdbcTemplate jdbc;

    // 요청 경로 분류와 결과만 저장하며 식별 실패는 발급 ID를 비워 둔다.
    public void insert(
            Long clientId, // 식별한 발급 ID, 식별 불가 시 null
            OffsetDateTime requestedAt, // 요청 진입 시각
            String method, // 요약 요청의 HTTP 메서드
            String endpoint, // 단건 또는 목록
            int status // 최종 HTTP 상태
    ) {
        jdbc.update("""
                INSERT INTO integration_call_logs
                    (api_client_id, requested_at, http_method, endpoint, response_status)
                VALUES (?, ?, ?, ?, ?)
                """, clientId, requestedAt, method, endpoint, status);
    }
}

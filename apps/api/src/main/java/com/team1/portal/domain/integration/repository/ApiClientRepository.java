package com.team1.portal.domain.integration.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

@Repository
@RequiredArgsConstructor
public class ApiClientRepository {
    private final NamedParameterJdbcTemplate jdbc;

    // 토큰 해시와 발급 이력을 저장하고 허용 사업을 연결한다.
    public long insert(
            String name, // 외부 연동 이름
            String scope, // 허용 권한
            String tokenHash, // 검증에 쓰는 SHA-256 해시
            long actorId, // 발급 관리자 ID
            OffsetDateTime issuedAt, // 발급 시각
            List<Long> businessIds // 접근을 허용할 사업 ID
    ) {
        Long id = jdbc.queryForObject("""
                INSERT INTO api_clients (name, scope, token_hash, issued_by, issued_at)
                VALUES (:name, :scope, :hash, :actorId, :issuedAt)
                RETURNING id
                """, Map.of("name", name, "scope", scope, "hash", tokenHash,
                "actorId", actorId, "issuedAt", issuedAt), Long.class);

        for (Long businessId : businessIds) {
            jdbc.update("""
                    INSERT INTO api_client_businesses (api_client_id, business_id)
                    VALUES (:id, :businessId)
                    """, Map.of("id", id, "businessId", businessId));
        }
        return id;
    }

    // 최초 폐기 기록만 저장하며 동시 폐기 요청에서도 기록을 덮어쓰지 않는다.
    public boolean revoke(long id, long actorId, OffsetDateTime revokedAt) {
        int updated = jdbc.update("""
                UPDATE api_clients
                SET revoked_by = :actorId, revoked_at = :revokedAt
                WHERE id = :id AND revoked_at IS NULL
                """, Map.of("id", id, "actorId", actorId, "revokedAt", revokedAt));

        return updated == 1 || Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM api_clients WHERE id = :id)
                """, Map.of("id", id), Boolean.class));
    }
}

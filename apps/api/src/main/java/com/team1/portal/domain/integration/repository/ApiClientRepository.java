package com.team1.portal.domain.integration.repository;

import com.team1.portal.domain.integration.dto.ApiClientListResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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

    // 원문이나 해시를 읽지 않고 발급·폐기 정보와 허용 사업을 한 번에 조회한다.
    public List<ApiClientListResponse.Item> list() {
        return jdbc.query("""
                SELECT c.id, c.name, c.scope, c.issued_at, c.revoked_at,
                       ARRAY(
                           SELECT CAST(b.business_id AS text)
                           FROM api_client_businesses b
                           WHERE b.api_client_id = c.id
                           ORDER BY b.business_id
                       ) AS businesses
                FROM api_clients c
                ORDER BY c.issued_at DESC, c.id DESC
                """, (row, index) -> {
            var revokedAt = row.getObject("revoked_at", OffsetDateTime.class);
            return new ApiClientListResponse.Item(
                    row.getString("id"), row.getString("name"), row.getString("scope"),
                    List.of((String[]) row.getArray("businesses").getArray()),
                    row.getObject("issued_at", OffsetDateTime.class).toInstant(),
                    revokedAt == null ? null : revokedAt.toInstant()
            );
        });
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
    // 폐기 시각과 권한을 함께 읽어 토큰의 현재 인증 상태를 판별한다.
    public Optional<Credential> findByHash(String tokenHash) {
        return jdbc.query("""
                SELECT id, scope, revoked_at
                FROM api_clients WHERE token_hash = :hash
                """, Map.of("hash", tokenHash),
                (row, index) -> new Credential(
                        row.getLong("id"), row.getString("scope"), row.getTimestamp("revoked_at") != null
                )).stream().findFirst();
    }

    // 토큰에 명시적으로 지정한 사업인지 확인한다.
    public boolean allowsBusiness(long clientId, long businessId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM api_client_businesses
                               WHERE api_client_id = :clientId AND business_id = :businessId)
                """, Map.of("clientId", clientId, "businessId", businessId), Boolean.class));
    }

    public record Credential(
            long id, // 발급 ID
            String scope, // 허용 권한
            boolean revoked // 폐기 여부
    ) {
    }
}

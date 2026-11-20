package com.team1.portal.domain.audit.repository;

import com.team1.portal.domain.audit.dto.AuditLogQuery;
import com.team1.portal.domain.audit.dto.AuditLogResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class AuditLogReadRepository {
    private final NamedParameterJdbcTemplate jdbc;

    // 감사 원문을 읽지 않고 필터에 맞는 기록의 기본 정보와 전체 건수를 조회한다.
    public AuditLogResponse findPage(AuditLogQuery query) {
        var conditions = new ArrayList<String>();
        var parameters = new MapSqlParameterSource();
        if (query.action() != null) {
            conditions.add("action = :action");
            parameters.addValue("action", query.action());
        }
        if (query.targetType() != null) {
            conditions.add("target_type = :targetType");
            parameters.addValue("targetType", query.targetType());
        }
        if (query.targetId() != null) {
            conditions.add("target_id = :targetId");
            parameters.addValue("targetId", query.targetId());
        }
        if (query.from() != null) {
            conditions.add("created_at >= :from");
            parameters.addValue("from", query.from().atOffset(ZoneOffset.UTC));
        }
        if (query.to() != null) {
            conditions.add("created_at < :to");
            parameters.addValue("to", query.to().atOffset(ZoneOffset.UTC));
        }

        String scope = " FROM audit_logs" + (conditions.isEmpty() ? "" : " WHERE " + String.join(" AND ", conditions));
        long total = jdbc.queryForObject("SELECT count(*)" + scope, parameters, Long.class);
        long offset = (long) query.page() * query.size();
        List<AuditLogResponse.Entry> items = List.of();
        if (offset < total) {
            parameters.addValue("offset", offset);
            parameters.addValue("size", query.size());
            items = jdbc.query("""
                    SELECT id, actor_id, action, target_type, target_id, created_at
                    """ + scope + " ORDER BY created_at DESC, id DESC LIMIT :size OFFSET :offset", parameters,
                    (row, index) -> new AuditLogResponse.Entry(
                            row.getString("id"), row.getString("actor_id"), row.getString("action"),
                            row.getString("target_type"), row.getString("target_id"),
                            row.getTimestamp("created_at").toInstant()
                    ));
        }
        return new AuditLogResponse(items, query.page(), query.size(), total, Math.ceilDiv(total, query.size()));
    }
}

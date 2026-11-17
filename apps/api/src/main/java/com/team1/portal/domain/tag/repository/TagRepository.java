package com.team1.portal.domain.tag.repository;

import com.team1.portal.domain.tag.dto.TagResponse;
import com.team1.portal.domain.tag.entity.TemplateTag;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class TagRepository {
    private final JdbcTemplate jdbc;
    private final EntityManager em;

    // 같은 사업·이름의 동시 등록은 기존 값을 바꾸지 않고 빈 결과로 반환한다.
    public Optional<TagResponse.TagInfo> create(long businessId, String name) {
        return jdbc.query("""
                INSERT INTO tags (business_id, name) VALUES (?, ?)
                ON CONFLICT (business_id, name) DO NOTHING
                RETURNING id, business_id, name, is_active, version
                """, (row, index) -> new TagResponse.TagInfo(
                row.getString("id"), row.getString("business_id"), row.getString("name"),
                row.getBoolean("is_active"), row.getLong("version")
        ), businessId, name).stream().findFirst();
    }

    // 선택 사업에 등록된 전체 태그 수를 조회한다.
    public long count(long businessId, String state) {
        return jdbc.queryForObject("SELECT count(*) FROM tags WHERE business_id = ?" + stateFilter(state),
                Long.class, businessId);
    }

    // 선택 사업의 태그를 이름·ID 순서로 페이지 조회한다.
    public List<TagResponse.TagInfo> list(long businessId, int size, int offset, String state) {
        return jdbc.query("SELECT id, business_id, name, is_active, version FROM tags WHERE business_id = ?"
                        + stateFilter(state) + " ORDER BY name, id LIMIT ? OFFSET ?",
                (row, index) -> new TagResponse.TagInfo(
                        row.getString("id"), row.getString("business_id"), row.getString("name"),
                        row.getBoolean("is_active"), row.getLong("version")
                ), businessId, size, offset);
    }

    // 고정된 선택 상태만 SQL 조건으로 변환하고 입력 문자열을 직접 붙이지 않는다.
    private String stateFilter(String state) {
        return switch (state) {
            case "active" -> " AND is_active = true";
            case "inactive" -> " AND is_active = false";
            case "all" -> "";
            default -> throw new IllegalArgumentException("태그 상태를 확인해 주세요.");
        };
    }

    // 연결 후보는 지정 사업의 태그만 ID 순으로 조회한다.
    public List<TemplateTag> findForBusiness(long businessId, List<Long> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return em.createQuery("""
                select t from TemplateTag t where t.business.id = :businessId and t.id in :ids order by t.id
                """, TemplateTag.class)
                .setParameter("businessId", businessId)
                .setParameter("ids", ids)
                .getResultList();
    }

}

package com.team1.portal.domain.tag;

import com.team1.portal.domain.tag.repository.TagRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class TagRepositoryTest {
    @Autowired
    private TagRepository tags;

    @Autowired
    private JdbcTemplate jdbc;

    // 사업별 이름 중복을 제한하고 중복 등록 뒤에도 같은 트랜잭션에서 조회할 수 있다.
    @Test
    void isolatesNamesByBusinessAndReturnsSortedPages() {
        long first = business();
        long second = business();
        var z = tags.create(first, "Z").orElseThrow();
        var a = tags.create(first, "A").orElseThrow();
        assertTrue(tags.create(first, "A").isEmpty());
        var other = tags.create(second, "A").orElseThrow();
        assertNotEquals(a.id(), other.id());
        assertEquals(2, tags.count(first, "active"));
        assertEquals(1, tags.count(second, "active"));
        assertEquals(List.of(a, z), tags.list(first, 20, 0, "active"));
        assertEquals(List.of(z), tags.list(first, 1, 1, "active"));
        assertTrue(tags.list(first, 1, 2, "active").isEmpty());
        assertEquals(Long.toString(first), a.businessId());
        assertEquals(List.of(Long.valueOf(a.id())), tags.findForBusiness(first,
                List.of(Long.valueOf(a.id()), Long.valueOf(other.id())))
                .stream().map(tag -> tag.getId()).toList());
        assertTrue(tags.findForBusiness(first, List.of(Long.valueOf(other.id()))).isEmpty());
        jdbc.update("UPDATE tags SET is_active = false WHERE id = ?", Long.valueOf(a.id()));
        assertEquals(1, tags.count(first, "active"));
        assertEquals(1, tags.count(first, "inactive"));
        assertEquals(2, tags.count(first, "all"));
        assertFalse(tags.list(first, 20, 0, "inactive").getFirst().isActive());
        assertTrue(tags.create(first, "A").isEmpty());

    }

    // 다른 시험·시드와 겹치지 않는 독립 사업을 준비한다.
    private long business() {
        return jdbc.queryForObject("INSERT INTO businesses (name) VALUES (?) RETURNING id",
                Long.class, "태그 시험 " + UUID.randomUUID());
    }
}

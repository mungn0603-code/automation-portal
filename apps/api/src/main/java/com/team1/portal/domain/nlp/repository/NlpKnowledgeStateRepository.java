package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.NlpKnowledgeRevisionResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;

@Repository
@RequiredArgsConstructor
public class NlpKnowledgeStateRepository {
    private final JdbcTemplate jdbc;

    // 원본 변경을 직렬화하도록 단일 판 행을 잠근다.
    public long lockRevision() {
        return jdbc.queryForObject(
                "SELECT revision FROM nlp_knowledge_state WHERE id = 1 FOR UPDATE", Long.class
        );
    }

    // 원본 변경과 같은 트랜잭션에서 판과 변경 시각을 갱신한다.
    public long advance(Instant now) {
        return jdbc.queryForObject("""
                UPDATE nlp_knowledge_state SET revision = revision + 1, updated_at = ?
                WHERE id = 1 RETURNING revision
                """, Long.class, Timestamp.from(now));
    }

    // 전체 지식의 단일 판 번호를 읽는다.
    public NlpKnowledgeRevisionResponse find() {
        return jdbc.queryForObject("""
                SELECT revision, updated_at FROM nlp_knowledge_state WHERE id = 1
                """, (row, index) -> new NlpKnowledgeRevisionResponse(
                row.getLong("revision"), row.getTimestamp("updated_at").toInstant()
        ));
    }
}

package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.nlp.dto.NlpKnowledgeRevisionResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class NlpKnowledgeStateRepository {
    private final JdbcTemplate jdbc;

    // 전체 지식의 단일 판 번호를 읽는다.
    public NlpKnowledgeRevisionResponse find() {
        return jdbc.queryForObject("""
                SELECT revision, updated_at FROM nlp_knowledge_state WHERE id = 1
                """, (row, index) -> new NlpKnowledgeRevisionResponse(
                row.getLong("revision"), row.getTimestamp("updated_at").toInstant()
        ));
    }
}

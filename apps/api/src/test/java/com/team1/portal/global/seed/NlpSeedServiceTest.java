package com.team1.portal.global.seed;

import com.team1.portal.domain.nlp.repository.NlpKnowledgeRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class NlpSeedServiceTest {
    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private NlpKnowledgeRepository knowledge;

    // 원본 Q&A·문서·출처·사업 범위를 보존하고 재실행해도 같은 ID와 연결을 유지한다.
    @Test
    void seedsOriginalKnowledgeIdempotently() {
        jdbc.update("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES ('admin01@example.com', '시드 관리자', 'ACTIVE', now(), now())
                ON CONFLICT (email) DO NOTHING
                """);
        for (String name : List.of("사업 1", "사업 2")) {
            jdbc.update("INSERT INTO businesses (name) VALUES (?) ON CONFLICT (name) DO NOTHING", name);
        }
        var service = new NlpSeedService(jdbc);
        var result = service.apply();
        assertEquals(5, result.documentCount());
        assertEquals(14, result.qaCount());
        var originals = SeedCsvReader.readQuotedOriginal(
                "qa.csv", "qa_key,business,question,answer,source_doc,source_page"
        );
        for (var row : originals) {
            var saved = jdbc.queryForMap("""
                    SELECT q.id, q.business_scope, q.question, q.answer, q.source_page, d.title
                    FROM qa_entries q JOIN documents d ON d.id = q.source_document_id
                    WHERE q.qa_key = ?
                    """, row.getFirst());
            assertEquals(row.get(2), saved.get("question"));
            assertEquals(row.get(3), saved.get("answer"));
            assertEquals(row.get(4), saved.get("title"));
            assertEquals(Integer.parseInt(row.get(5)), saved.get("source_page"));
            assertEquals(row.get(1).isBlank() ? "ALL" : "SELECTED", saved.get("business_scope"));
            int expectedLinks = row.get(1).isBlank() ? 0 : row.get(1).split(";").length;
            assertEquals(expectedLinks, jdbc.queryForObject(
                    "SELECT count(*) FROM qa_businesses WHERE qa_id = ?", Integer.class, saved.get("id")
            ));
        }
        long businessId = jdbc.queryForObject("SELECT id FROM businesses WHERE name = '사업 1'", Long.class);
        jdbc.update("UPDATE businesses SET is_active = true WHERE id = ?", businessId);
        assertTrue(knowledge.findAllowedSources(businessId).qaKeys().containsAll(
                originals.stream().map(List::getFirst).toList()
        ));
        var questionIds = jdbc.queryForList("SELECT qa_key, id FROM qa_entries ORDER BY qa_key");
        var documentIds = jdbc.queryForList("SELECT title, id, index_status FROM documents ORDER BY title");
        assertEquals(result, service.apply());
        assertEquals(questionIds, jdbc.queryForList("SELECT qa_key, id FROM qa_entries ORDER BY qa_key"));
        assertEquals(documentIds, jdbc.queryForList("SELECT title, id, index_status FROM documents ORDER BY title"));
    }
}

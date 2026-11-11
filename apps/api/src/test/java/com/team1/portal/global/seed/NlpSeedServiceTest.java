package com.team1.portal.global.seed;

import com.team1.portal.domain.nlp.repository.NlpKnowledgeRepository;
import org.junit.jupiter.api.BeforeEach;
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

    // 운영 원본의 등록 관리자와 공개 사업을 준비하고 시험 뒤 롤백한다.
    @BeforeEach
    void setUp() {
        jdbc.update("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES ('admin01@example.com', '시드 관리자', 'ACTIVE', now(), now())
                ON CONFLICT (email) DO NOTHING
                """);
        for (String name : List.of("사업 1", "사업 2")) {
            jdbc.update("INSERT INTO businesses (name) VALUES (?) ON CONFLICT (name) DO NOTHING", name);
        }
    }

    // 운영 지식 전체와 의도별 답변 대상을 보존하고 재실행해도 같은 ID와 연결을 유지한다.
    @Test
    void seedsOriginalKnowledgeIdempotently() {
        var service = new NlpSeedService(jdbc);
        var result = service.apply();
        assertEquals(5, result.documentCount());
        assertEquals(14, result.qaCount());
        assertEquals(16, result.intentCount());
        assertEquals(128, result.exampleCount());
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
        var intents = SeedCsvReader.readQuotedOriginal(
                "intents.csv", "intent_key,name,business,target_type,target"
        );
        for (var row : intents) {
            var saved = jdbc.queryForMap("""
                    SELECT i.name, i.business_scope, i.target_type,
                        CASE i.target_type WHEN 'QA' THEN q.qa_key WHEN 'DOC' THEN d.title
                            ELSE i.screen_path END AS target
                    FROM nlp_intents i
                    LEFT JOIN qa_entries q ON q.id = i.qa_id
                    LEFT JOIN documents d ON d.id = i.document_id
                    WHERE i.intent_key = ?
                    """, row.getFirst());
            assertEquals(row.get(1), saved.get("name"));
            assertEquals("ALL", saved.get("business_scope"));
            assertEquals(row.get(3), saved.get("target_type"));
            assertEquals(row.get(4), saved.get("target"));
        }
        var savedExamples = jdbc.queryForList("""
                SELECT i.intent_key, e.example FROM nlp_intent_examples e
                JOIN nlp_intents i ON i.id = e.intent_id
                """);
        for (var row : SeedCsvReader.readQuotedOriginal("intent_examples.csv", "intent_key,example")) {
            assertTrue(savedExamples.contains(java.util.Map.of("intent_key", row.get(0), "example", row.get(1))));
        }
        long businessId = jdbc.queryForObject("SELECT id FROM businesses WHERE name = '사업 1'", Long.class);
        jdbc.update("UPDATE businesses SET is_active = true WHERE id = ?", businessId);
        assertTrue(knowledge.findAllowedSources(businessId).qaKeys().containsAll(
                originals.stream().map(List::getFirst).toList()
        ));
        var questionIds = jdbc.queryForList("SELECT qa_key, id FROM qa_entries ORDER BY qa_key");
        var documentIds = jdbc.queryForList("SELECT title, id, index_status FROM documents ORDER BY title");
        var intentIds = jdbc.queryForList("SELECT intent_key, id FROM nlp_intents ORDER BY intent_key");
        var exampleIds = jdbc.queryForList("SELECT intent_id, example, id FROM nlp_intent_examples ORDER BY id");
        assertEquals(result, service.apply());
        assertEquals(questionIds, jdbc.queryForList("SELECT qa_key, id FROM qa_entries ORDER BY qa_key"));
        assertEquals(documentIds, jdbc.queryForList("SELECT title, id, index_status FROM documents ORDER BY title"));
        assertEquals(intentIds, jdbc.queryForList("SELECT intent_key, id FROM nlp_intents ORDER BY intent_key"));
        assertEquals(exampleIds, jdbc.queryForList("SELECT intent_id, example, id FROM nlp_intent_examples ORDER BY id"));
    }

    // 문서 원본 변경을 반영하고 같은 파일의 색인은 유지하며 선택 빈 값은 null로 저장한다.
    @Test
    void synchronizesChangedMetadataAndNullableFields() {
        var service = new NlpSeedService(jdbc);
        service.apply();
        String title = "사내 생활 안내서 (예시)";
        long id = jdbc.queryForObject("SELECT id FROM documents WHERE title = ?", Long.class, title);
        jdbc.update("UPDATE documents SET index_status = 'READY' WHERE id = ?", id);
        int revision = jdbc.queryForObject("SELECT content_revision FROM documents WHERE id = ?", Integer.class, id);
        service.apply();
        assertEquals("READY", jdbc.queryForObject("SELECT index_status FROM documents WHERE id = ?", String.class, id));
        jdbc.update("UPDATE documents SET index_error = '이전 오류' WHERE id = ?", id);
        var document = List.of(title, "시드 시험 문서", "", "", "수정.pdf", "");
        var question = List.of("QA-01", "사업 1", "수정 질문", "수정 답변", "", "");

        service.apply(List.of(document), List.of(question));

        var saved = jdbc.queryForMap("""
                SELECT d.id, t.name, d.effective_date, d.original_filename,
                    d.storage_key, d.index_status, d.index_error, d.content_revision
                FROM documents d JOIN document_types t ON t.id = d.document_type_id WHERE d.id = ?
                """, id);
        assertEquals(id, saved.get("id"));
        assertEquals("시드 시험 문서", saved.get("name"));
        assertNull(saved.get("effective_date"));
        assertEquals("수정.pdf", saved.get("original_filename"));
        assertEquals("seed/dummy-pack/08_문서/수정.pdf", saved.get("storage_key"));
        assertEquals("PENDING", saved.get("index_status"));
        assertNull(saved.get("index_error"));
        assertEquals(revision + 1, saved.get("content_revision"));
        var qa = jdbc.queryForMap("SELECT source_document_id, source_page FROM qa_entries WHERE qa_key = 'QA-01'");
        assertNull(qa.get("source_document_id"));
        assertNull(qa.get("source_page"));

        service.apply(
                List.of(List.of(title, "시드 시험 문서", "", "2026-11-11", "", "https://example.com/updated")),
                List.of()
        );
        var link = jdbc.queryForMap("SELECT * FROM documents WHERE id = ?", id);
        assertEquals("LINK", link.get("source_type"));
        assertEquals("https://example.com/updated", link.get("external_url"));
        assertNull(link.get("storage_key"));
        assertNull(link.get("original_filename"));
        assertEquals("UNSUPPORTED", link.get("index_status"));
        assertEquals(revision + 2, link.get("content_revision"));
        assertEquals(java.sql.Date.valueOf("2026-11-11"), link.get("effective_date"));
    }

}

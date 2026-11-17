package com.team1.portal.global.seed;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpQaSaveRequest;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeRepository;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.service.NlpQaService;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class NlpSeedServiceTest {
    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private NlpKnowledgeRepository knowledge;

    @Autowired
    private NlpKnowledgeStateRepository state;

    @Autowired
    private NlpQaService qaService;

    @Autowired
    private Clock clock;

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

    // 원본·ID·연결을 보존하고 무변경 재실행은 판을 유지하며 시드 이전 판의 관리 저장은 거부한다.
    @Test
    void seedsOriginalKnowledgeIdempotently() {
        var service = new NlpSeedService(jdbc, state, clock);
        jdbc.update("UPDATE qa_entries SET answer = answer || ' 수정' WHERE qa_key = 'QA-01'");
        long previousRevision = state.find().revision();
        var result = service.apply();
        assertEquals(previousRevision + 1, state.find().revision());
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
        var seededState = state.find();
        assertEquals(result, service.apply());
        assertEquals(seededState, state.find());
        assertEquals(questionIds, jdbc.queryForList("SELECT qa_key, id FROM qa_entries ORDER BY qa_key"));
        assertEquals(documentIds, jdbc.queryForList("SELECT title, id, index_status FROM documents ORDER BY title"));
        assertEquals(intentIds, jdbc.queryForList("SELECT intent_key, id FROM nlp_intents ORDER BY intent_key"));
        assertEquals(exampleIds, jdbc.queryForList("SELECT intent_id, example, id FROM nlp_intent_examples ORDER BY id"));

        var admin = new AuthResponse.UserInfo(
                "1", "admin01@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );
        var error = assertThrows(BusinessException.class, () -> qaService.update(
                admin, questionIds.getFirst().get("id").toString(), new NlpQaSaveRequest(
                        previousRevision, "QA-01", "오래된 질문", "오래된 답변", "ALL", List.of(), null, null, true
                )
        ));
        assertEquals(ErrorCode.CONFLICT, error.getErrorCode());
        assertEquals(seededState, state.find());
    }

    // 삭제된 동명 문서는 유지하고 시드의 현재 문서·출처를 새 ID로 연결한 뒤 재실행해도 중복되지 않는다.
    @Test
    void seedsCurrentDocumentWithoutReactivatingDeletedNamesake() {
        var service = new NlpSeedService(jdbc, state, clock);
        service.apply();
        String title = "사내 생활 안내서 (예시)";
        long oldId = jdbc.queryForObject(
                "SELECT id FROM documents WHERE title = ? AND deleted_at IS NULL", Long.class, title
        );
        jdbc.update("UPDATE documents SET deleted_at = now() WHERE id = ?", oldId);
        service.apply();
        long currentId = jdbc.queryForObject(
                "SELECT id FROM documents WHERE title = ? AND deleted_at IS NULL", Long.class, title
        );
        assertNotEquals(oldId, currentId);
        assertNotNull(jdbc.queryForObject(
                "SELECT deleted_at FROM documents WHERE id = ?", java.sql.Timestamp.class, oldId
        ));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM documents WHERE title = ?", Integer.class, title));
        var originals = SeedCsvReader.readQuotedOriginal(
                "qa.csv", "qa_key,business,question,answer,source_doc,source_page"
        );
        for (var original : originals) {
            if (original.get(4).equals(title)) {
                assertEquals(currentId, jdbc.queryForObject(
                        "SELECT source_document_id FROM qa_entries WHERE qa_key = ?", Long.class, original.getFirst()
                ));
            }
        }
        var after = state.find();
        service.apply();
        assertEquals(after, state.find());
        assertEquals(currentId, jdbc.queryForObject(
                "SELECT id FROM documents WHERE title = ? AND deleted_at IS NULL", Long.class, title
        ));
    }

    // 문서 원본 변경을 반영하고 같은 파일의 색인은 유지하며 선택 빈 값은 null로 저장한다.
    @Test
    void synchronizesChangedMetadataAndNullableFields() {
        var service = new NlpSeedService(jdbc, state, clock);
        service.apply();
        String title = "사내 생활 안내서 (예시)";
        long id = jdbc.queryForObject("SELECT id FROM documents WHERE title = ?", Long.class, title);
        jdbc.update("UPDATE documents SET index_status = 'READY' WHERE id = ?", id);
        int revision = jdbc.queryForObject("SELECT content_revision FROM documents WHERE id = ?", Integer.class, id);
        var knowledgeState = state.find();
        service.apply();
        assertEquals(knowledgeState, state.find());
        assertEquals("READY", jdbc.queryForObject("SELECT index_status FROM documents WHERE id = ?", String.class, id));
        jdbc.update("UPDATE documents SET index_error = '이전 오류' WHERE id = ?", id);
        var document = List.of(title, "시드 시험 문서", "", "", "수정.pdf", "");
        var question = List.of("QA-01", "사업 1", "수정 질문", "수정 답변", "", "");

        service.apply(List.of(document), List.of(question));
        assertEquals(knowledgeState.revision() + 1, state.find().revision());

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
        assertEquals(knowledgeState.revision() + 2, state.find().revision());
        var link = jdbc.queryForMap("SELECT * FROM documents WHERE id = ?", id);
        assertEquals("LINK", link.get("source_type"));
        assertEquals("https://example.com/updated", link.get("external_url"));
        assertNull(link.get("storage_key"));
        assertNull(link.get("original_filename"));
        assertEquals("UNSUPPORTED", link.get("index_status"));
        assertEquals(revision + 2, link.get("content_revision"));
        assertEquals(java.sql.Date.valueOf("2026-11-11"), link.get("effective_date"));
    }

    // 의도·Q&A·예시·공개 사업의 개별 복구 변경은 판을 한 번 올리고 무변경 재실행은 유지한다.
    @ParameterizedTest
    @ValueSource(strings = {"QA", "INTENT", "EXAMPLE", "DOCUMENT_BUSINESS", "QA_BUSINESS", "INTENT_BUSINESS"})
    void advancesRevisionForEachSeedChange(String scenario) {
        var service = new NlpSeedService(jdbc, state, clock);
        service.apply();
        String intentKey = SeedCsvReader.readQuotedOriginal(
                "intents.csv", "intent_key,name,business,target_type,target"
        ).getFirst().getFirst();
        long intentId = jdbc.queryForObject(
                "SELECT id FROM nlp_intents WHERE intent_key = ?", Long.class, intentKey
        );
        long businessId = jdbc.queryForObject("SELECT id FROM businesses WHERE name = '사업 1'", Long.class);
        long qaId = jdbc.queryForObject("SELECT id FROM qa_entries WHERE qa_key = 'QA-01'", Long.class);
        switch (scenario) {
            case "QA" -> jdbc.update(
                    "UPDATE qa_entries SET answer = answer || ' 수정', is_active = false WHERE id = ?", qaId
            );
            case "INTENT" -> jdbc.update(
                    "UPDATE nlp_intents SET name = name || ' 수정', is_active = false WHERE id = ?", intentId
            );
            case "EXAMPLE" -> jdbc.update("DELETE FROM nlp_intent_examples WHERE id = ("
                    + "SELECT min(id) FROM nlp_intent_examples WHERE intent_id = ?)", intentId);
            case "DOCUMENT_BUSINESS" -> jdbc.update("""
                    INSERT INTO document_businesses (document_id, business_id)
                    SELECT id, ? FROM documents WHERE title = '사내 생활 안내서 (예시)'
                    """, businessId);
            case "QA_BUSINESS" -> jdbc.update(
                    "DELETE FROM qa_businesses WHERE qa_id = ? AND business_id = ?", qaId, businessId
            );
            case "INTENT_BUSINESS" -> jdbc.update(
                    "INSERT INTO nlp_intent_businesses (intent_id, business_id) VALUES (?, ?)", intentId, businessId
            );
        }
        long previousRevision = state.find().revision();
        service.apply();
        var changedState = state.find();
        assertEquals(previousRevision + 1, changedState.revision());
        service.apply();
        assertEquals(changedState, state.find());
    }

}

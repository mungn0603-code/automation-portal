package com.team1.portal.domain.nlp.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class NlpKnowledgeRepositoryTest {
    @Autowired
    private NlpKnowledgeRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    private long business;
    private long otherBusiness;
    private long documentType;
    private long author;

    // 실제 업무 데이터와 충돌하지 않는 메타데이터를 트랜잭션 안에 만들고 시험 후 롤백한다.
    @BeforeEach
    void setUp() {
        business = createBusiness(true);
        otherBusiness = createBusiness(true);
        documentType = jdbc.queryForObject(
                "INSERT INTO document_types (name) VALUES (?) RETURNING id", Long.class, key()
        );
        author = jdbc.queryForObject("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES (?, '시험 작성자', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, key() + "@example.com");
    }

    // 공통 자료와 현재 사업 자료만 반환하고 다른 사업·범위 미지정 자료는 제외한다.
    @Test
    void filtersSourcesByTheirOwnBusinessScope() {
        long common = document("ALL", "READY");
        long selected = document("SELECTED", "READY");
        long other = document("SELECTED", "READY");
        long unassigned = document("SELECTED", "READY");
        linkDocument(selected, business);
        linkDocument(other, otherBusiness);
        String commonQa = qa("ALL", true);
        String selectedQa = qa("SELECTED", true);
        String otherQa = qa("SELECTED", true);
        String unassignedQa = qa("SELECTED", true);
        linkQa(selectedQa, business);
        linkQa(otherQa, otherBusiness);

        var sources = repository.findAllowedSources(business);

        assertTrue(sources.docIds().containsAll(List.of("" + common, "" + selected)));
        assertFalse(sources.docIds().contains("" + other));
        assertFalse(sources.docIds().contains("" + unassigned));
        assertTrue(sources.qaKeys().containsAll(List.of(commonQa, selectedQa)));
        assertFalse(sources.qaKeys().contains(otherQa));
        assertFalse(sources.qaKeys().contains(unassignedQa));
    }

    // 다른 사업에도 연결된 자료는 현재 사업 연결이 있으면 한 번만 허용한다.
    @Test
    void allowsMultiBusinessSourcesWithoutDuplicates() {
        long document = document("SELECTED", "READY");
        String qa = qa("SELECTED", true);
        for (long id : List.of(business, otherBusiness)) {
            linkDocument(document, id);
            linkQa(qa, id);
        }

        var sources = repository.findAllowedSources(business);

        assertEquals(1, sources.docIds().stream().filter(value -> value.equals("" + document)).count());
        assertEquals(1, sources.qaKeys().stream().filter(qa::equals).count());
    }

    // 삭제·색인 대기·처리 중·실패·미지원 문서와 비활성 Q&A는 전송하지 않는다.
    @Test
    void excludesDeletedUnreadyAndInactiveSources() {
        long deleted = document("ALL", "READY");
        jdbc.update("UPDATE documents SET deleted_at = now() WHERE id = ?", deleted);
        var blocked = new java.util.ArrayList<Long>();
        blocked.add(deleted);
        for (String state : List.of("PENDING", "PROCESSING", "FAILED", "UNSUPPORTED")) {
            blocked.add(document("ALL", state));
        }
        String inactiveQa = qa("ALL", false);

        var sources = repository.findAllowedSources(business);

        for (long id : blocked) {
            assertFalse(sources.docIds().contains("" + id));
        }
        assertFalse(sources.qaKeys().contains(inactiveQa));
    }

    // 공통 범위에 사업 연결이 섞인 잘못된 자료는 전체 공개로 해석하지 않는다.
    @Test
    void deniesContradictoryCommonScope() {
        long document = document("ALL", "READY");
        String qa = qa("ALL", true);
        linkDocument(document, business);
        linkQa(qa, business);

        var sources = repository.findAllowedSources(business);

        assertFalse(sources.docIds().contains("" + document));
        assertFalse(sources.qaKeys().contains(qa));
    }

    // 비활성·없는 사업에서는 공통 자료도 노출하지 않는다.
    @Test
    void deniesInactiveOrMissingBusiness() {
        document("ALL", "READY");
        qa("ALL", true);
        long inactive = createBusiness(false);
        for (long id : List.of(inactive, Long.MAX_VALUE)) {
            var sources = repository.findAllowedSources(id);
            assertTrue(sources.docIds().isEmpty());
            assertTrue(sources.qaKeys().isEmpty());
        }
    }

    // 원문 색인이 없는 외부 링크는 검색 가능한 문서 ID로 보내지 않는다.
    @Test
    void excludesExternalLinkEvenIfMarkedReady() {
        long document = jdbc.queryForObject("""
                INSERT INTO documents (title, business_scope, document_type_id, source_type, external_url,
                    index_status, created_by, created_at, updated_at)
                VALUES (?, 'ALL', ?, 'LINK', 'https://example.com', 'READY', ?, now(), now()) RETURNING id
                """, Long.class, key(), documentType, author);

        assertFalse(repository.findAllowedSources(business).docIds().contains("" + document));
    }

    // 출처 문서의 사업 범위를 Q&A 접근 범위로 대신 사용하지 않는다.
    @Test
    void keepsQaScopeIndependentFromSourceDocument() {
        long source = document("SELECTED", "READY");
        linkDocument(source, otherBusiness);
        String qa = qa("SELECTED", true);
        linkQa(qa, business);
        jdbc.update("UPDATE qa_entries SET source_document_id = ?, source_page = 1 WHERE qa_key = ?", source, qa);

        var sources = repository.findAllowedSources(business);

        assertTrue(sources.qaKeys().contains(qa));
        assertFalse(sources.docIds().contains("" + source));
    }

    // DB에서도 잘못된 공개 범위·빈 질문·없는 출처의 쪽수를 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE qa_entries SET business_scope = 'UNKNOWN' WHERE qa_key = ?",
            "UPDATE qa_entries SET question = ' ' WHERE qa_key = ?",
            "UPDATE qa_entries SET source_page = 1 WHERE qa_key = ?"
    })
    void enforcesQaConstraints(String sql) {
        String qa = qa("ALL", true);

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(sql, qa));
    }

    // 파일·링크 출처 정보가 섞이면 DB가 저장을 거부한다.
    @Test
    void enforcesDocumentSourceConstraint() {
        long document = document("ALL", "READY");

        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "UPDATE documents SET external_url = 'https://example.com' WHERE id = ?", document
        ));
    }

    // 전체 전송의 대상 변환·사업명 순서·출처·예시 연결과 비활성 제외를 실제 DB에서 확인한다.
    @Test
    void buildsCompleteKnowledgeSnapshot() {
        String commonQa = qa("ALL", true);
        String selectedQa = qa("SELECTED", true);
        String inactiveQa = qa("ALL", false);
        linkQa(selectedQa, otherBusiness);
        linkQa(selectedQa, business);
        long source = document("ALL", "PENDING");
        jdbc.update("UPDATE qa_entries SET source_document_id = ?, source_page = 2 WHERE qa_key = ?",
                source, selectedQa);
        long qaIntent = intent("QA", commonQa, null, true);
        long docIntent = intent("DOC", null, source, true);
        long screenIntent = intent("SCREEN", null, null, true);
        long inactiveIntent = intent("SCREEN", null, null, false);
        long blockedQaIntent = intent("QA", inactiveQa, null, true);
        jdbc.update("UPDATE nlp_intents SET business_scope = 'SELECTED' WHERE id = ?", qaIntent);
        for (long id : List.of(otherBusiness, business)) {
            jdbc.update("INSERT INTO nlp_intent_businesses (intent_id, business_id) VALUES (?, ?)", qaIntent, id);
        }
        jdbc.update("UPDATE businesses SET is_active = false WHERE id = ?", otherBusiness);

        var snapshot = repository.findSnapshot(12);
        String businessNames = jdbc.queryForObject(
                "SELECT string_agg(name, ';' ORDER BY id) FROM businesses WHERE id IN (?, ?)",
                String.class, business, otherBusiness
        );
        String title = jdbc.queryForObject("SELECT title FROM documents WHERE id = ?", String.class, source);
        String qaIntentKey = intentKey(qaIntent);
        String docIntentKey = intentKey(docIntent);
        String screenIntentKey = intentKey(screenIntent);
        var mappedIntent = snapshot.intents().stream()
                .filter(value -> value.intentKey().equals(qaIntentKey)).findFirst().orElseThrow();
        var mappedQa = snapshot.qa().stream()
                .filter(value -> value.qaKey().equals(selectedQa)).findFirst().orElseThrow();
        assertEquals(12, snapshot.revision());
        assertEquals(commonQa, mappedIntent.target());
        assertEquals(businessNames, mappedIntent.business());
        assertTrue(snapshot.intents().stream().anyMatch(value -> value.intentKey().equals(docIntentKey)
                && value.target().equals(title) && value.business().isEmpty()));
        assertTrue(snapshot.intents().stream().anyMatch(value -> value.intentKey().equals(screenIntentKey)
                && value.target().equals("/tasks")));
        assertTrue(snapshot.examples().stream().anyMatch(value -> value.intentKey().equals(qaIntentKey)
                && value.example().equals("시험 예시")));
        for (long id : List.of(inactiveIntent, blockedQaIntent)) {
            String blockedKey = intentKey(id);
            assertFalse(snapshot.intents().stream().anyMatch(value -> value.intentKey().equals(blockedKey)));
            assertFalse(snapshot.examples().stream().anyMatch(value -> value.intentKey().equals(blockedKey)));
        }
        assertFalse(snapshot.qa().stream().anyMatch(value -> value.qaKey().equals(inactiveQa)));
        assertEquals(businessNames, mappedQa.business());
        assertEquals(title, mappedQa.sourceDoc());
        assertEquals(2, mappedQa.sourcePage());
        var common = snapshot.qa().stream().filter(value -> value.qaKey().equals(commonQa)).findFirst().orElseThrow();
        assertEquals("", common.business());
        assertEquals("", common.sourceDoc());
        assertNull(common.sourcePage());
    }

    // 삭제 문서 의도·예시와 전송용 Q&A 출처는 제외하되 DB 원본 연결은 보존한다.
    @Test
    void excludesDeletedTargetsWithoutChangingStoredKnowledge() {
        long deleted = document("ALL", "READY");
        long intent = intent("DOC", null, deleted, true);
        String qa = qa("ALL", true);
        jdbc.update("UPDATE qa_entries SET source_document_id = ?, source_page = 1 WHERE qa_key = ?", deleted, qa);
        jdbc.update("UPDATE documents SET deleted_at = now() WHERE id = ?", deleted);

        var snapshot = repository.findSnapshot(13);
        String intentKey = intentKey(intent);
        assertFalse(snapshot.intents().stream().anyMatch(value -> value.intentKey().equals(intentKey)));
        assertFalse(snapshot.examples().stream().anyMatch(value -> value.intentKey().equals(intentKey)));
        var preservedQa = snapshot.qa().stream().filter(value -> value.qaKey().equals(qa)).findFirst().orElseThrow();
        assertEquals("", preservedQa.sourceDoc());
        assertNull(preservedQa.sourcePage());
        assertEquals(deleted, jdbc.queryForObject(
                "SELECT source_document_id FROM qa_entries WHERE qa_key = ?", Long.class, qa));
        assertEquals(1, jdbc.queryForObject(
                "SELECT source_page FROM qa_entries WHERE qa_key = ?", Integer.class, qa));
        assertTrue(jdbc.queryForObject("SELECT is_active FROM nlp_intents WHERE id = ?", Boolean.class, intent));
    }

    // 변환에 필요한 종류별 대상과 예시 하나를 가진 의도를 저장한다.
    private long intent(String type, String qaKey, Long documentId, boolean active) {
        Long qaId = qaKey == null ? null : jdbc.queryForObject(
                "SELECT id FROM qa_entries WHERE qa_key = ?", Long.class, qaKey
        );
        long id = jdbc.queryForObject("""
                INSERT INTO nlp_intents (intent_key, name, business_scope, target_type, qa_id,
                    document_id, screen_path, is_active, created_at, updated_at)
                VALUES (?, '시험 의도', 'ALL', ?, ?, ?, ?, ?, now(), now()) RETURNING id
                """, Long.class, key(), type, qaId, documentId, "SCREEN".equals(type) ? "/tasks" : null, active);
        jdbc.update("INSERT INTO nlp_intent_examples (intent_id, example, created_at) VALUES (?, '시험 예시', now())", id);
        return id;
    }

    // 전송 결과에서 독립적으로 만든 의도를 찾을 고유 키를 조회한다.
    private String intentKey(long id) {
        return jdbc.queryForObject("SELECT intent_key FROM nlp_intents WHERE id = ?", String.class, id);
    }

    // 활성 여부를 지정한 독립 사업을 저장한다.
    private long createBusiness(boolean active) {
        return jdbc.queryForObject("INSERT INTO businesses (name, is_active) VALUES (?, ?) RETURNING id",
                Long.class, key(), active);
    }

    // 파일 저장 작업 없이 검색 권한 조회에 필요한 문서 메타데이터만 준비한다.
    private long document(String scope, String indexStatus) {
        return jdbc.queryForObject("""
                INSERT INTO documents (title, business_scope, document_type_id, source_type, storage_key,
                    original_filename, index_status, created_by, created_at, updated_at)
                VALUES (?, ?, ?, 'FILE', 'test/file.pdf', 'file.pdf', ?, ?, now(), now()) RETURNING id
                """, Long.class, key(), scope, documentType, indexStatus, author);
    }

    // 의도·문서와 독립적으로 자체 사업 범위와 활성 상태를 가진 Q&A를 저장한다.
    private String qa(String scope, boolean active) {
        String key = key();
        jdbc.update("""
                INSERT INTO qa_entries (qa_key, business_scope, question, answer, is_active, created_at, updated_at)
                VALUES (?, ?, '시험 질문', '시험 답변', ?, now(), now())
                """, key, scope, active);
        return key;
    }

    // 문서를 지정 사업에 연결한다.
    private void linkDocument(long document, long businessId) {
        jdbc.update("INSERT INTO document_businesses (document_id, business_id) VALUES (?, ?)", document, businessId);
    }

    // Q&A 키를 찾아 지정 사업에 연결한다.
    private void linkQa(String qaKey, long businessId) {
        jdbc.update("INSERT INTO qa_businesses (qa_id, business_id) SELECT id, ? FROM qa_entries WHERE qa_key = ?",
                businessId, qaKey);
    }

    // 기존 시드·다른 시험과 겹치지 않는 키를 만든다.
    private String key() {
        return "nlp-test-" + UUID.randomUUID();
    }
}

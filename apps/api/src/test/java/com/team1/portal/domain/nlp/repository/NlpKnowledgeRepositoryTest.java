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

    // DB에서도 잘못된 공개 범위·빈 질문·없는 출처의 쪽수와 잘못된 파일 구성을 거부한다.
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

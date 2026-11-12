package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.dto.NlpQaSaveRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class NlpQaRepositoryTest {
    @Autowired
    private BusinessRepository businesses;

    @Autowired
    private NlpQaRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    // 복수 사업·비활성·삭제 출처·페이지 경계를 보존하고 상세 원문을 조회한다.
    @Test
    void readsQaPageAndDetailWithoutBusinessDuplicates() {
        String key = UUID.randomUUID().toString();
        long firstBusiness = jdbc.queryForObject(
                "INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, key + "-1"
        );
        long secondBusiness = jdbc.queryForObject(
                "INSERT INTO businesses (name, is_active) VALUES (?, false) RETURNING id", Long.class, key + "-2"
        );
        long author = jdbc.queryForObject("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES (?, '작성자', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, key + "@example.com");
        long type = jdbc.queryForObject("INSERT INTO document_types (name) VALUES (?) RETURNING id", Long.class, key);
        long document = jdbc.queryForObject("""
                INSERT INTO documents (title, business_scope, document_type_id, source_type, external_url,
                    created_by, created_at, updated_at, deleted_at)
                VALUES (?, 'ALL', ?, 'LINK', 'https://example.com', ?, now(), now(), now()) RETURNING id
                """, Long.class, key, type, author);
        assertFalse(repository.sourceExists(document));
        jdbc.update("UPDATE documents SET deleted_at = null WHERE id = ?", document);
        assertTrue(repository.sourceExists(document));
        var request = new NlpQaSaveRequest(
                4L, key, "질문\n원문", "답변\n원문", "SELECTED",
                List.of(Long.toString(firstBusiness), Long.toString(secondBusiness)),
                Long.toString(document), 3, false
        );
        long selected = repository.create(request, List.of(firstBusiness, secondBusiness), document, Instant.now());
        long common = insertQa(key + "-common", "ALL", true);
        jdbc.update("UPDATE documents SET deleted_at = now() WHERE id = ?", document);
        long total = jdbc.queryForObject("SELECT count(*) FROM qa_entries", Long.class);
        int offset = jdbc.queryForObject("SELECT count(*) FROM qa_entries WHERE id < ?", Integer.class, selected);
        var page = repository.findAll(new NlpPageQuery(offset, 1));
        assertEquals(total, page.totalElements());
        assertEquals(total, page.totalPages());
        assertEquals(1, page.items().size());
        var item = page.items().getFirst();
        assertEquals(Long.toString(selected), item.id());
        assertEquals(key, item.qaKey());
        assertFalse(item.active());
        assertEquals("SELECTED", item.businessScope());
        assertEquals(List.of(Long.toString(firstBusiness), Long.toString(secondBusiness)),
                item.businesses().stream().map(business -> business.id()).toList());
        assertFalse(item.businesses().getLast().active());
        assertEquals(Long.toString(document), item.source().documentId());
        assertEquals(key, item.source().documentTitle());
        assertEquals(3, item.source().page());
        assertTrue(item.source().deleted());
        var detail = repository.findDetail(selected, 4L).orElseThrow();
        assertEquals(4L, detail.revision());
        assertEquals("질문\n원문", detail.question());
        assertEquals("답변\n원문", detail.answer());
        assertEquals(Long.toString(document), detail.sourceDocumentId());
        assertEquals(3, detail.sourcePage());
        assertEquals(List.of(Long.toString(firstBusiness), Long.toString(secondBusiness)), detail.businessIds());
        assertFalse(detail.active());
        var commonDetail = repository.findDetail(common, 4L).orElseThrow();
        assertTrue(commonDetail.businessIds().isEmpty());
        assertNull(commonDetail.sourceDocumentId());
        assertNull(commonDetail.sourcePage());
        var next = repository.findAll(new NlpPageQuery(offset + 1, 1)).items().getFirst();
        assertEquals(Long.toString(common), next.id());
        assertNull(next.source());
        assertTrue(next.businesses().isEmpty());
        assertTrue(next.active());
        var outside = repository.findAll(new NlpPageQuery((int) total + 1, 1));
        assertTrue(outside.items().isEmpty());
        assertEquals(total, outside.totalElements());
        long missing = jdbc.queryForObject("SELECT max(id) + 1 FROM qa_entries", Long.class);
        assertTrue(repository.findDetail(missing, 4L).isEmpty());
        jdbc.update("UPDATE qa_entries SET source_page = null WHERE id = ?", selected);
        assertNull(repository.findDetail(selected, 4L).orElseThrow().sourcePage());
        assertNull(repository.findAll(new NlpPageQuery(offset, 1)).items().getFirst().source().page());
    }

    // 출처 없는 등록의 원문·비활성·사업·생성 시각을 보존하고 키·사업 유효성을 조회한다.
    @Test
    void createsQaWithBusinessesAndOriginalText() {
        String key = UUID.randomUUID().toString();
        long business = jdbc.queryForObject("INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, key);
        var request = new NlpQaSaveRequest(
                4L, key, "질문\n원문", "답변\n원문", "SELECTED", List.of(Long.toString(business)), null, null, false
        );
        Instant now = Instant.parse("2026-11-12T00:00:00Z");
        assertEquals(1L, businesses.countByIdInAndActiveTrue(List.of(business)));
        long id = repository.create(request, List.of(business), null, now);
        assertTrue(repository.keyExists(key));
        var detail = repository.findDetail(id, 5L).orElseThrow();
        assertEquals(request.question(), detail.question());
        assertEquals(request.answer(), detail.answer());
        assertEquals(request.businessIds(), detail.businessIds());
        assertFalse(detail.active());
        assertNull(detail.sourceDocumentId());
        assertNull(detail.sourcePage());
        assertEquals(now, jdbc.queryForObject("SELECT created_at FROM qa_entries WHERE id = ?",
                java.sql.Timestamp.class, id).toInstant());
        jdbc.update("UPDATE businesses SET is_active = false WHERE id = ?", business);
        assertEquals(0L, businesses.countByIdInAndActiveTrue(List.of(business)));
    }

    // 출처·사업·상태를 교체해도 Q&A ID·생성 시각과 의도의 FK 연결은 유지한다.
    @Test
    void updatesQaWithoutBreakingIntentReference() {
        String key = UUID.randomUUID().toString();
        long author = jdbc.queryForObject("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES (?, '작성자', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, key + "@example.com");
        long type = jdbc.queryForObject("INSERT INTO document_types (name) VALUES (?) RETURNING id", Long.class, key);
        long document = jdbc.queryForObject("""
                INSERT INTO documents (title, business_scope, document_type_id, source_type, external_url,
                    created_by, created_at, updated_at)
                VALUES (?, 'ALL', ?, 'LINK', 'https://example.com', ?, now(), now()) RETURNING id
                """, Long.class, key, type, author);
        long business = jdbc.queryForObject("INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, key);
        Instant created = Instant.parse("2026-11-01T00:00:00Z");
        long id = repository.create(new NlpQaSaveRequest(
                4L, key, "이전", "이전", "ALL", List.of(), Long.toString(document), 1, true
        ), List.of(), document, created);
        long intent = jdbc.queryForObject("""
                INSERT INTO nlp_intents (intent_key, name, business_scope, target_type, qa_id,
                    is_active, created_at, updated_at)
                VALUES (?, '연결 의도', 'ALL', 'QA', ?, true, now(), now()) RETURNING id
                """, Long.class, key, id);
        var request = new NlpQaSaveRequest(
                4L, key + "-new", "변경 질문\n원문", "변경 답변\n원문", "SELECTED",
                List.of(Long.toString(business)), null, null, false
        );
        Instant now = Instant.parse("2026-11-12T00:00:00Z");
        repository.update(id, request, List.of(business), null, now);
        var detail = repository.findDetail(id, 5L).orElseThrow();
        assertEquals(Long.toString(id), detail.id());
        assertEquals(request.qaKey(), detail.qaKey());
        assertEquals(request.question(), detail.question());
        assertEquals(request.answer(), detail.answer());
        assertEquals(request.businessIds(), detail.businessIds());
        assertFalse(detail.active());
        assertNull(detail.sourceDocumentId());
        assertNull(detail.sourcePage());
        assertEquals(created, jdbc.queryForObject("SELECT created_at FROM qa_entries WHERE id = ?",
                java.sql.Timestamp.class, id).toInstant());
        assertEquals(now, jdbc.queryForObject("SELECT updated_at FROM qa_entries WHERE id = ?",
                java.sql.Timestamp.class, id).toInstant());
        assertEquals(id, jdbc.queryForObject("SELECT qa_id FROM nlp_intents WHERE id = ?", Long.class, intent));
        assertTrue(jdbc.queryForObject("SELECT is_active FROM nlp_intents WHERE id = ?", Boolean.class, intent));
        assertFalse(repository.keyExistsExcept(request.qaKey(), id));
        assertTrue(repository.keyExistsExcept(request.qaKey(), id + 1));
        repository.update(id, new NlpQaSaveRequest(
                5L, key, "질문", "답변", "ALL", List.of(), Long.toString(document), null, true
        ), List.of(), document, now);
        var restored = repository.findDetail(id, 6L).orElseThrow();
        assertTrue(restored.active());
        assertTrue(restored.businessIds().isEmpty());
        assertEquals(Long.toString(document), restored.sourceDocumentId());
        assertNull(restored.sourcePage());
    }

    // 질문·답변의 줄바꿈 원문을 보존하는 Q&A를 만든다.
    private long insertQa(
            String key, // 고유 Q&A 키
            String scope, // 공개 범위
            boolean active // 활성 상태
    ) {
        return jdbc.queryForObject("""
                INSERT INTO qa_entries (qa_key, question, answer, business_scope, is_active, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, now(), now()) RETURNING id
                """, Long.class, key, "질문\n원문", "답변\n원문", scope, active);
    }
}

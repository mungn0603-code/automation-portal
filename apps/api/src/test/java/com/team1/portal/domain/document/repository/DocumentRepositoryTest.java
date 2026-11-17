package com.team1.portal.domain.document.repository;

import com.team1.portal.domain.document.dto.DocumentCreateRequest;
import com.team1.portal.domain.document.storage.DocumentFileStorage.StoredFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class DocumentRepositoryTest {
    @Autowired
    private DocumentRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    private String unique;
    private long type;
    private long business;
    private long author;

    // 문서 등록의 종류·사업·등록자를 격리된 시험 트랜잭션에 준비한다.
    @BeforeEach
    void setUp() {
        unique = UUID.randomUUID().toString();
        type = jdbc.queryForObject(
                "INSERT INTO document_types (name) VALUES (?) RETURNING id", Long.class, unique
        );
        business = jdbc.queryForObject(
                "INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, unique
        );
        author = jdbc.queryForObject("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES (?, '시험 등록자', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, unique + "@example.com");
    }

    // 실제 DB에 파일 메타데이터·사업 연결·초기 상태를 저장하고 제목 고유 제약을 확인한다.
    @Test
    void persistsPdfMetadataAndBusinessScope() {
        var request = new DocumentCreateRequest(unique, Long.toString(type), "SELECTED",
                List.of(Long.toString(business)), LocalDate.of(2026, 11, 13));
        var file = new StoredFile(unique + ".pdf", "manual.pdf", 12);
        assertTrue(repository.activeTypeExists(type));
        assertFalse(repository.titleExists(unique));

        long id = repository.create(request, file, List.of(business), author, Instant.EPOCH);
        var stored = jdbc.queryForMap("SELECT * FROM documents WHERE id = ?", id);
        assertEquals(file.key(), stored.get("storage_key"));
        assertEquals("manual.pdf", stored.get("original_filename"));
        assertEquals("FILE", stored.get("source_type"));
        assertEquals(12L, stored.get("file_size_bytes"));
        assertEquals("SELECTED", stored.get("business_scope"));
        assertEquals("PENDING", stored.get("index_status"));
        assertEquals(1, stored.get("content_revision"));
        assertEquals(author, stored.get("created_by"));
        assertEquals(request.effectiveDate(), ((java.sql.Date) stored.get("effective_date")).toLocalDate());
        assertEquals(business, jdbc.queryForObject(
                "SELECT business_id FROM document_businesses WHERE document_id = ?", Long.class, id
        ));
        assertTrue(repository.titleExists(unique));
        var visible = repository.find(id, business, false).orElseThrow();
        assertEquals(List.of(Long.toString(business)), visible.metadata().businessIds());
        assertEquals(file.key(), visible.storageKey());
        assertEquals(java.util.Map.of(id, unique), repository.visibleTitles(business, List.of(id), true));
        assertTrue(repository.visibleTitles(Long.MAX_VALUE, List.of(id), false).isEmpty());
        jdbc.update("UPDATE businesses SET is_active = false WHERE id = ?", business);
        assertTrue(repository.visibleTitles(business, List.of(id), false).isEmpty());
        jdbc.update("UPDATE businesses SET is_active = true WHERE id = ?", business);
        assertNull(visible.metadata().pageCount());
        assertEquals(12L, visible.metadata().fileSizeBytes());
        assertEquals(Instant.EPOCH, visible.metadata().updatedAt());
        assertEquals(Long.toString(author), visible.metadata().createdBy().id());
        assertEquals("시험 등록자", visible.metadata().createdBy().name());
        assertTrue(repository.find(id, Long.MAX_VALUE, false).isEmpty());
        assertTrue(repository.list(business, false, 100, 0).stream().anyMatch(row -> row.id() == id));

        assertThrows(DuplicateKeyException.class,
                () -> repository.create(request, file, List.of(business), author, Instant.EPOCH));
    }

    // 삭제된 제목은 새 ID로 재사용하고 이전 원본·버전은 유지하며 미삭제 중복은 DB에서 거부한다.
    @Test
    void reusesDeletedTitleAndPreservesOriginalVersion() {
        var request = new DocumentCreateRequest(unique, Long.toString(type), "ALL", List.of(), null);
        var oldFile = new StoredFile("old.pdf", "old.pdf", 12);
        long oldId = repository.create(request, oldFile, List.of(), author, Instant.EPOCH);
        assertTrue(repository.titleExists(unique));
        repository.markDeleted(oldId, Instant.EPOCH);
        assertFalse(repository.titleExists(unique));
        assertTrue(repository.visibleTitles(business, List.of(oldId), false).isEmpty());
        long currentId = repository.create(
                request, new StoredFile("new.pdf", "new.pdf", 20), List.of(), author, Instant.EPOCH.plusSeconds(1)
        );
        assertNotEquals(oldId, currentId);
        assertTrue(repository.titleExists(unique));
        var deleted = repository.find(oldId, null, false).orElseThrow();
        assertEquals(unique, deleted.metadata().title());
        assertEquals(Instant.EPOCH, deleted.metadata().deletedAt());
        assertEquals("old.pdf", repository.version(oldId, 1).orElseThrow().storageKey());
        assertNull(repository.find(currentId, null, false).orElseThrow().metadata().deletedAt());
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM documents WHERE title = ?", Integer.class, unique));
        assertThrows(DuplicateKeyException.class,
                () -> repository.create(request, oldFile, List.of(), author, Instant.EPOCH));
    }

    // 비활성·공개 범위와 관계없이 실제 문서 ID 참조만 세고 문서 삭제 후에도 Q&A는 유지한다.
    @Test
    void countsActiveAndInactiveQaReferencesByDocumentId() {
        var request = new DocumentCreateRequest(unique, Long.toString(type), "ALL", List.of(), null);
        long id = repository.createLink(request, "https://example.com/manual", List.of(), author, Instant.EPOCH);
        assertEquals(0, repository.referencingQaCount(id));
        jdbc.update("""
                INSERT INTO qa_entries (qa_key, question, answer, business_scope, source_document_id, is_active,
                    created_at, updated_at)
                VALUES (?, '질문', '답변', 'ALL', ?, true, now(), now()),
                       (?, '질문', '답변', 'SELECTED', ?, false, now(), now()),
                       (?, '다른 질문', '답변', 'ALL', NULL, true, now(), now())
                """, unique + "-active", id, unique + "-inactive", id, unique + "-unrelated");
        jdbc.update("INSERT INTO qa_businesses (qa_id, business_id) SELECT id, ? FROM qa_entries WHERE qa_key = ?",
                business, unique + "-inactive");
        assertEquals(2, repository.referencingQaCount(id));
        repository.markDeleted(id, Instant.EPOCH);
        assertEquals(2, repository.referencingQaCount(id));
    }

    // 새 PDF 판은 등록자별로 보존하고 같은 내용 판의 스냅샷은 덮어쓰지 않는다.
    @Test
    void preservesBothPdfVersionsAndKeepsCurrentPointer() {
        var request = new DocumentCreateRequest(unique, Long.toString(type), "ALL", List.of(), LocalDate.of(2026, 1, 1));
        long id = repository.create(request, new StoredFile("old.pdf", "old.pdf", 12), List.of(), author, Instant.EPOCH);
        jdbc.update("UPDATE documents SET effective_date = ? WHERE id = ?", LocalDate.of(2026, 2, 1), id);
        repository.replaceFile(id, new StoredFile("new.pdf", "new.pdf", 20), Instant.EPOCH.plusSeconds(1));
        repository.snapshotVersion(id, author, Instant.EPOCH.plusSeconds(1));
        repository.snapshotVersion(id, author, Instant.EPOCH.plusSeconds(2));
        assertEquals(2, repository.versionCount(id));
        var versions = repository.versions(id, 20, 0);
        assertEquals(List.of(2, 1), versions.stream().map(row -> row.metadata().contentRevision()).toList());
        assertTrue(versions.getFirst().metadata().current());
        assertFalse(versions.getLast().metadata().current());
        assertEquals(Instant.EPOCH.plusSeconds(1), versions.getFirst().metadata().createdAt());
        assertEquals("old.pdf", repository.version(id, 1).orElseThrow().storageKey());
        assertEquals("new.pdf", repository.version(id, 2).orElseThrow().storageKey());
        assertEquals(20L, repository.find(id, null, false).orElseThrow().metadata().fileSizeBytes());
        assertNull(repository.find(id, null, false).orElseThrow().metadata().pageCount());
        assertTrue(repository.versions(id, 20, 20).isEmpty());
        assertTrue(repository.version(id, 3).isEmpty());
        repository.restoreVersion(id, 1, Instant.EPOCH.plusSeconds(3));
        repository.snapshotVersion(id, author, Instant.EPOCH.plusSeconds(3));
        assertEquals(3, repository.versionCount(id));
        assertEquals("old.pdf", repository.version(id, 3).orElseThrow().storageKey());
        assertEquals("new.pdf", repository.version(id, 2).orElseThrow().storageKey());
        assertEquals("old.pdf", repository.find(id, null, false).orElseThrow().storageKey());
        assertTrue(repository.version(id, 3).orElseThrow().metadata().current());
        assertFalse(repository.version(id, 1).orElseThrow().metadata().current());
        assertEquals(LocalDate.of(2026, 1, 1), repository.version(id, 3).orElseThrow().metadata().effectiveDate());
        assertEquals(LocalDate.of(2026, 2, 1), repository.version(id, 2).orElseThrow().metadata().effectiveDate());
        assertEquals(LocalDate.of(2026, 1, 1), repository.find(id, null, false).orElseThrow().metadata().effectiveDate());
        var index = new DocumentIndexRepository(
                new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc)
        );
        assertEquals(java.util.Set.of("old.pdf", "new.pdf"), new java.util.HashSet<>(index.fileKeys(id)));
    }

    // LINK는 원본·쪽수·크기 없이 공개 사업과 함께 저장하고 PDF와 같은 제목 제약을 사용한다.
    @ParameterizedTest
    @ValueSource(strings = {"ALL", "SELECTED"})
    void persistsExternalLinkWithoutFileMetadata(String scope) {
        var ids = scope.equals("ALL") ? List.<Long>of() : List.of(business);
        var request = new DocumentCreateRequest(unique, Long.toString(type), scope,
                ids.stream().map(Object::toString).toList(), null);
        long id = repository.createLink(
                request, "https://example.com/manual", ids, author, Instant.EPOCH
        );
        var row = repository.find(id, business, false).orElseThrow();
        assertEquals("LINK", row.metadata().sourceType());
        assertEquals("READY", row.metadata().indexStatus());
        assertEquals("https://example.com/manual", row.metadata().externalUrl());
        assertEquals(ids.stream().map(Object::toString).toList(), row.metadata().businessIds());
        assertEquals(java.util.Map.of(id, unique), repository.visibleTitles(business, List.of(id), false));
        assertNull(row.storageKey());
        assertNull(row.metadata().originalFilename());
        assertNull(row.metadata().pageCount());
        assertNull(row.metadata().fileSizeBytes());
        if (scope.equals("SELECTED")) {
            assertTrue(repository.find(id, Long.MAX_VALUE, false).isEmpty());
        }
        assertTrue(repository.titleExists(unique));
        assertThrows(DuplicateKeyException.class,
                () -> repository.createLink(
                        request, "https://example.com/other", ids, author, Instant.EPOCH
                ));
    }

}

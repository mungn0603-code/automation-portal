package com.team1.portal.domain.document.repository;

import com.team1.portal.domain.document.dto.DocumentCreateRequest;
import com.team1.portal.domain.document.storage.DocumentFileStorage.StoredFile;
import org.junit.jupiter.api.Test;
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

    // 실제 DB에 파일 메타데이터·사업 연결·초기 상태를 저장하고 제목 고유 제약을 확인한다.
    @Test
    void persistsPdfMetadataAndBusinessScope() {
        String unique = UUID.randomUUID().toString();
        long type = jdbc.queryForObject(
                "INSERT INTO document_types (name) VALUES (?) RETURNING id", Long.class, unique
        );
        long business = jdbc.queryForObject(
                "INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, unique
        );
        long author = jdbc.queryForObject("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES (?, '시험 등록자', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, unique + "@example.com");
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
}

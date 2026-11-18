package com.team1.portal.domain.document;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.document.dto.CreateDocumentTypeRequest;
import com.team1.portal.domain.document.dto.UpdateDocumentTypeRequest;
import com.team1.portal.domain.document.dto.DocumentCreateRequest;
import com.team1.portal.domain.document.repository.DocumentRepository;
import com.team1.portal.domain.document.service.DocumentTypeManagementService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
class DocumentTypeManagementPersistenceTest {
    @Autowired
    private DocumentTypeManagementService service;

    @Autowired
    private DocumentRepository documents;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EntityManager em;

    // 숨김·이름 변경은 현재 문서와 삭제 이력을 보존하고 버전·선택 목록·사용 집계를 일치시킨다.
    @Test
    void preservesDocumentsAndHistoryWhileChangingDisplaySettings() {
        String key = "type-" + UUID.randomUUID();
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        em.persist(actor);
        em.flush();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var created = service.create(admin, new CreateDocumentTypeRequest(key, 7, true)).documentType();
        String id = created.id();
        long typeId = Long.parseLong(id);
        assertEquals(0L, created.version());
        assertFalse(created.isInUse());
        long current = documents.createLink(new DocumentCreateRequest(key, id, "ALL", List.of(), null),
                "https://example.com/manual", List.of(), actor.getId(), Instant.EPOCH);
        long deleted = documents.createLink(new DocumentCreateRequest(key + " 삭제", id, "ALL", List.of(), null),
                "https://example.com/deleted", List.of(), actor.getId(), Instant.EPOCH);
        jdbc.update("UPDATE documents SET deleted_at = now() WHERE id = ?", deleted);
        var hidden = service.update(admin, id, new UpdateDocumentTypeRequest(0L, key + " 수정", 2, false)).documentType();
        assertEquals(1L, hidden.version());
        assertEquals(2L, hidden.documentCount());
        assertTrue(hidden.isInUse());
        assertFalse(documents.activeTypeExists(typeId));
        assertTrue(documents.types().stream().noneMatch(type -> type.id().equals(id)));
        assertEquals(key + " 수정", documents.find(current, null, false).orElseThrow().metadata().documentTypeName());
        assertTrue(documents.find(deleted, null, false).isPresent());
        assertEquals(typeId, jdbc.queryForObject("SELECT document_type_id FROM documents WHERE id = ?", Long.class, current));
        var listed = service.list(admin, "inactive").items().stream()
                .filter(type -> type.id().equals(id)).findFirst().orElseThrow();
        assertEquals(hidden, listed);
        assertTrue(service.list(admin, "active").items().stream().noneMatch(type -> type.id().equals(id)));
        assertEquals(hidden, service.update(admin, id,
                new UpdateDocumentTypeRequest(1L, key + " 수정", 2, false)).documentType());
        assertEquals(2L, jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE target_type = 'DOCUMENT_TYPE' AND target_id = ?", Long.class, typeId));
        var shown = service.update(admin, id, new UpdateDocumentTypeRequest(1L, key + " 수정", 2, true)).documentType();
        assertEquals(2L, shown.version());
        assertTrue(documents.activeTypeExists(typeId));
        assertTrue(documents.types().stream().anyMatch(type -> type.id().equals(id) && type.name().equals(key + " 수정")));
        assertEquals(3L, jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE target_type = 'DOCUMENT_TYPE' AND target_id = ?", Long.class, typeId));
        assertEquals(1, jdbc.queryForObject("SELECT content_revision FROM documents WHERE id = ?", Integer.class, current));
    }

    // JDBC 관리 목록은 이름이 아닌 표시 순서·ID로 정렬하고 숨긴 이름도 예약한다.
    @Test
    void ordersKindsAndReservesHiddenNames() {
        String key = "type-order-" + UUID.randomUUID();
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        em.persist(actor);
        em.flush();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var first = service.create(admin, new CreateDocumentTypeRequest(key + " Z", 8, false)).documentType();
        var second = service.create(admin, new CreateDocumentTypeRequest(key + " A", 8, false)).documentType();
        var earlier = service.create(admin, new CreateDocumentTypeRequest(key + " M", 7, false)).documentType();
        assertEquals(List.of(earlier.id(), first.id(), second.id()), service.list(admin, "all").items().stream()
                .filter(type -> type.name().startsWith(key)).map(type -> type.id()).toList());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.create(admin, new CreateDocumentTypeRequest(first.name(), 0, true))).getErrorCode());
    }

    // 삭제된 문서만 남아도 종류 삭제를 거부하고 원본 문서와 감사 상태를 보존한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsActiveAndDeletedDocumentReferences(boolean deleted) {
        String key = "type-used-" + UUID.randomUUID();
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        em.persist(actor);
        em.flush();
        var admin = admin(actor);
        var created = service.create(admin, new CreateDocumentTypeRequest(key, 0, true)).documentType();
        long docId = documents.createLink(new DocumentCreateRequest(key, created.id(), "ALL", List.of(), null),
                "https://example.com/manual", List.of(), actor.getId(), Instant.EPOCH);
        if (deleted) {
            jdbc.update("UPDATE documents SET deleted_at = now() WHERE id = ?", docId);
        }
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.delete(admin, created.id(), 0L)).getErrorCode());
        assertTrue(documents.find(docId, null, false).isPresent());
        assertEquals(Long.valueOf(created.id()), jdbc.queryForObject(
                "SELECT document_type_id FROM documents WHERE id = ?", Long.class, docId));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE target_type = 'DOCUMENT_TYPE' AND target_id = ?",
                Long.class, Long.valueOf(created.id())));
    }

    // 활성·숨김 미사용 종류 삭제는 감사와 이름 재사용을 보장한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletesUnusedKindAndAllowsNameReuse(boolean active) {
        String key = "type-delete-" + UUID.randomUUID();
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        em.persist(actor);
        em.flush();
        var admin = admin(actor);
        var created = service.create(admin, new CreateDocumentTypeRequest(key, 0, active)).documentType();
        var result = service.delete(admin, created.id(), 0L);
        assertEquals(created.id(), result.documentTypeId());
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM document_types WHERE id = ?",
                Long.class, Long.valueOf(created.id())));
        var log = jdbc.queryForMap("""
                SELECT before_data::text, after_data::text FROM audit_logs
                WHERE target_type = 'DOCUMENT_TYPE' AND target_id = ? AND action = 'DOCUMENT_TYPE_DELETE'
                """, Long.valueOf(created.id()));
        assertTrue(log.get("before_data").toString().contains(key));
        assertTrue(log.get("after_data").toString().contains("ADMIN"));
        var replacement = service.create(admin, new CreateDocumentTypeRequest(key, 0, true)).documentType();
        assertNotEquals(created.id(), replacement.id());
        assertEquals(0L, replacement.version());
    }

    // 감사에 실제 저장된 사용자 ID를 전달할 관리자 응답을 만든다.
    private AuthResponse.UserInfo admin(User actor) {
        return new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }
}

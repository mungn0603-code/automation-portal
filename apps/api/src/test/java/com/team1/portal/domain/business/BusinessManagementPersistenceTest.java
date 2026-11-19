package com.team1.portal.domain.business;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.dto.CreateBusinessRequest;
import com.team1.portal.domain.business.dto.UpdateBusinessRequest;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.service.BusinessManagementService;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.service.OptionService;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.domain.organization.entity.Area;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class BusinessManagementPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private BusinessManagementService service;

    @Autowired
    private OptionService options;

    @Autowired
    private JdbcTemplate jdbc;

    // 이름·순서·숨김을 저장해도 과정 ID·소속을 유지하고 활성 선택 목록과 버전·감사를 함께 반영한다.
    @Test
    void preservesCourseReferencesAndTracksSettingsWithoutNoOpWrites() {
        String key = "business-" + UUID.randomUUID();
        var actor = new User(key + "@example.com", "목록 관리자", UserStatus.ACTIVE, null);
        var org = new OrgUnit(key, 0, true, false);
        em.persist(actor);
        em.persist(org);
        em.flush();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var created = service.create(admin, new CreateBusinessRequest(key, 10, true)).business();
        long id = Long.parseLong(created.id());
        assertEquals(0L, created.version());
        assertEquals(0L, created.courseCount());
        var business = em.find(Business.class, id);
        var course = new Course(business, org, new CreateCourseRequest(created.id(), key, org.getId().toString(),
                "기존 과정", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31), null, List.of()));
        // 보관 여부와 무관하게 사용 중 과정으로 집계해야 한다.
        ReflectionTestUtils.setField(course, "deletedAt", Instant.parse("2026-11-18T00:00:00Z"));
        em.persist(course);
        em.flush();
        long courseId = course.getId();
        assertTrue(options.businesses(admin).items().stream().anyMatch(item -> item.id().equals(created.id())));
        var hidden = service.update(admin, created.id(), new UpdateBusinessRequest(0L, key + " 수정", 2, false)).business();
        assertEquals(1L, hidden.version());
        assertEquals(1L, hidden.courseCount());
        em.clear();
        var stored = em.find(Business.class, id);
        assertFalse(stored.isActive());
        assertEquals(2, stored.getSortOrder());
        assertEquals(key + " 수정", stored.getName());
        assertEquals(id, em.find(Course.class, courseId).getBusiness().getId());
        assertFalse(options.businesses(admin).items().stream().anyMatch(item -> item.id().equals(created.id())));
        var listed = service.list(admin, "inactive").items().stream()
                .filter(item -> item.id().equals(created.id())).findFirst().orElseThrow();
        assertEquals(1L, listed.courseCount());
        assertEquals(1L, listed.version());
        assertTrue(listed.isInUse());
        var restored = service.update(admin, created.id(), new UpdateBusinessRequest(1L, key + " 수정", 2, true)).business();
        assertEquals(2L, restored.version());
        var same = service.update(admin, created.id(), new UpdateBusinessRequest(2L, key + " 수정", 2, true)).business();
        assertEquals(2L, same.version());
        em.flush();
        em.clear();
        assertTrue(options.businesses(admin).items().stream().anyMatch(item -> item.id().equals(created.id())));
        assertEquals(3L, em.createQuery("select count(a) from AuditLog a where a.targetType = 'BUSINESS' and a.targetId = :id",
                Long.class).setParameter("id", id).getSingleResult());
        var audit = em.createQuery("select a.afterData from AuditLog a where a.targetType = 'BUSINESS' and a.targetId = :id",
                String.class).setParameter("id", id).getResultList();
        assertTrue(audit.stream().allMatch(value -> value.contains("ADMIN")));
        assertEquals(2L, em.find(Business.class, id).getVersion());
        var unused = service.create(admin, new CreateBusinessRequest(key + " 미사용", 20, false)).business();
        assertFalse(unused.isInUse());
        var deleted = service.delete(admin, unused.id(), unused.version());
        em.clear();
        assertEquals(unused.id(), deleted.businessId());
        assertNull(em.find(Business.class, Long.valueOf(unused.id())));
        assertEquals(2L, em.createQuery("select count(a) from AuditLog a where a.targetType = 'BUSINESS' and a.targetId = :id",
                Long.class).setParameter("id", Long.valueOf(unused.id())).getSingleResult());
        var recreated = service.create(admin, new CreateBusinessRequest(key + " 미사용", 20, true)).business();
        assertNotEquals(unused.id(), recreated.id());
    }

    // 직접 참조 8종은 원본의 활성·삭제·보관 여부와 무관하게 사업 삭제를 막는다.
    @ParameterizedTest
    @ValueSource(strings = {"COURSE", "TEMPLATE", "DOCUMENT", "QA", "INTENT", "QUESTION", "IMPORT", "TAG"})
    void protectsEveryBusinessReferenceEvenWhenCourseCountIsZero(String kind) {
        String key = "usage-" + UUID.randomUUID();
        var business = new Business(key, 0, false);
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        em.persist(business);
        em.persist(actor);
        em.flush();
        long id = business.getId();
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        switch (kind) {
            case "COURSE" -> {
                var org = new OrgUnit(key, 0, true, false);
                em.persist(org);
                var course = new Course(business, org, new CreateCourseRequest(Long.toString(id), key,
                        org.getId().toString(), key, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31), null, List.of()));
                ReflectionTestUtils.setField(course, "deletedAt", Instant.parse("2026-11-18T00:00:00Z"));
                em.persist(course);
                em.flush();
            }
            case "TEMPLATE" -> {
                var area = new Area(key, key, 0, true, false);
                em.persist(area);
                em.flush();
                jdbc.update("""
                        INSERT INTO task_templates (business_id, area_id, template_key, title, reference_type,
                            is_active, created_at, updated_at)
                        VALUES (?, ?, ?, ?, 'ALWAYS', false, now(), now())
                        """, id, area.getId(), key, key);
            }
            case "DOCUMENT" -> {
                long typeId = jdbc.queryForObject("INSERT INTO document_types (name) VALUES (?) RETURNING id", Long.class, key);
                long documentId = jdbc.queryForObject("""
                        INSERT INTO documents (document_type_id, title, source_type, external_url, created_by,
                            created_at, updated_at, deleted_at)
                        VALUES (?, ?, 'LINK', 'https://example.com', ?, now(), now(), now()) RETURNING id
                        """, Long.class, typeId, key, actor.getId());
                jdbc.update("INSERT INTO document_businesses (document_id, business_id) VALUES (?, ?)", documentId, id);
            }
            case "QA" -> {
                long qaId = jdbc.queryForObject("""
                        INSERT INTO qa_entries (qa_key, question, answer, is_active, created_at, updated_at)
                        VALUES (?, '질문', '답변', false, now(), now()) RETURNING id
                        """, Long.class, key);
                jdbc.update("INSERT INTO qa_businesses (qa_id, business_id) VALUES (?, ?)", qaId, id);
            }
            case "INTENT" -> {
                long intentId = jdbc.queryForObject("""
                        INSERT INTO nlp_intents (intent_key, name, target_type, screen_path, is_active, created_at, updated_at)
                        VALUES (?, ?, 'SCREEN', '/documents', false, now(), now()) RETURNING id
                        """, Long.class, key, key);
                jdbc.update("INSERT INTO nlp_intent_businesses (intent_id, business_id) VALUES (?, ?)", intentId, id);
            }
            case "QUESTION" -> jdbc.update("""
                    INSERT INTO question_logs (user_id, business_id, conversation_id, request_type, masked_query,
                        status, context_used, response_snapshot, intents_snapshot, created_at)
                    VALUES (?, ?, ?, 'QUESTION', '보존 질문', 'no_answer', false, '{}'::jsonb, '[]'::jsonb, now())
                    """, actor.getId(), id, UUID.randomUUID());
            case "IMPORT" -> jdbc.update("""
                    INSERT INTO course_import_jobs (business_id, created_by, file_name, status, summary,
                        validation_snapshot, missing_courses, required_warning_keys, created_at, cancelled_at, cancelled_by)
                    VALUES (?, ?, 'usage.csv', 'CANCELLED', '{}'::jsonb, '{}'::jsonb, '[]'::jsonb, '[]'::jsonb, now(), now(), ?)
                    """, id, actor.getId(), actor.getId());
            case "TAG" -> jdbc.update("INSERT INTO tags (business_id, name, is_active) VALUES (?, ?, false)", id, key);
            default -> throw new IllegalArgumentException("알 수 없는 참조 종류");
        }
        var listed = service.list(admin, "inactive").items().stream()
                .filter(item -> item.id().equals(Long.toString(id))).findFirst().orElseThrow();
        assertEquals(kind.equals("COURSE") ? 1L : 0L, listed.courseCount());
        assertTrue(listed.isInUse());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.delete(admin, Long.toString(id), 0L)).getErrorCode());
        assertNotNull(em.find(Business.class, id));
        assertEquals(0L, em.createQuery("select count(a) from AuditLog a where a.targetType = 'BUSINESS' and a.targetId = :id",
                Long.class).setParameter("id", id).getSingleResult());
    }
}

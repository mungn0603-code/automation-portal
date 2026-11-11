package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.QuestionRetentionRequest;
import com.team1.portal.domain.nlp.service.QuestionRetentionService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class QuestionRetentionRepositoryTest {
    @Autowired
    private QuestionRetentionService service;

    @Autowired
    private JdbcTemplate jdbc;

    // 실제 DB 설정과 전후 감사·버전을 함께 저장하고 해제·무변경·충돌 동작을 확인한다.
    @Test
    void persistsVersionedSettingsWithAudit() {
        long actorId = jdbc.queryForObject("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES (?, '보관 설정 관리자', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, "retention-" + UUID.randomUUID() + "@example.com");
        var user = new AuthResponse.UserInfo(
                "" + actorId, "test@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );
        var before = service.get(user);
        int days = Integer.valueOf(30).equals(before.retentionDays()) ? 31 : 30;
        var saved = service.update(user, new QuestionRetentionRequest(before.version(), days));
        assertEquals(before.version() + 1, saved.version());
        assertEquals(days, saved.retentionDays());
        assertEquals("" + actorId, saved.updatedBy());
        assertEquals(saved, service.get(user));
        var audit = jdbc.queryForMap("""
                SELECT actor_id, before_data->>'version' AS before_version,
                    after_data->>'retentionDays' AS retention_days
                FROM audit_logs WHERE actor_id = ? AND action = 'UPDATE_QUESTION_RETENTION'
                """, actorId);
        assertEquals(actorId, audit.get("actor_id"));
        assertEquals("" + before.version(), audit.get("before_version"));
        assertEquals("" + days, audit.get("retention_days"));
        assertEquals(saved, service.update(user, new QuestionRetentionRequest(saved.version(), days)));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE actor_id = ? AND action = 'UPDATE_QUESTION_RETENTION'",
                Long.class, actorId
        ));
        var stale = assertThrows(BusinessException.class,
                () -> service.update(user, new QuestionRetentionRequest(before.version(), days)));
        assertEquals(ErrorCode.CONFLICT, stale.getErrorCode());
        var disabled = service.update(user, new QuestionRetentionRequest(saved.version(), null));
        assertNull(disabled.retentionDays());
        assertEquals(saved.version() + 1, disabled.version());
    }
}

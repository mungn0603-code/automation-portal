package com.team1.portal.domain.nlp.repository;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.QuestionRetentionRequest;
import com.team1.portal.domain.nlp.service.QuestionRetentionService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@SpringBootTest
@Transactional
class QuestionRetentionRepositoryTest {
    @Autowired
    private QuestionRetentionService service;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private QuestionRetentionRepository repository;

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

    // 만료된 처리 가능 기록만 배치 한도대로 지우고 미처리·경계·최신 기록과 내용 없는 감사를 보존한다.
    @Test
    void deletesOnlyExpiredEligibleRecordsInBatches() {
        String key = UUID.randomUUID().toString();
        long actorId = jdbc.queryForObject("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES (?, '보관 정리 시험', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, "purge-" + key + "@example.com");
        long businessId = jdbc.queryForObject(
                "INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, "purge-" + key
        );
        var now = Instant.parse("2000-01-02T00:00:00Z");
        var cutoff = Instant.parse("2000-01-01T00:00:00Z");
        var logs = new QuestionLogRepository(new NamedParameterJdbcTemplate(jdbc));
        var statuses = List.of(
                "answered", "clarify", "pii_warning", "no_answer", "no_answer", "answered", "answered"
        );
        var ids = new ArrayList<Long>();
        for (int index = 0; index < statuses.size(); index++) {
            var created = index < 5 ? cutoff.minusSeconds(1) : cutoff.plusSeconds(index - 5);
            logs.save(new QuestionLogRepository.Entry(
                    actorId, businessId, UUID.randomUUID(), QuestionLogRepository.RequestType.QUESTION,
                    "보관 검증 질문", statuses.get(index), null, null, false, "{}", "[]", created
            ));
            ids.add(jdbc.queryForObject(
                    "SELECT max(id) FROM question_logs WHERE user_id = ?", Long.class, actorId
            ));
        }
        jdbc.update("UPDATE question_logs SET handled_by = ?, handled_at = ? WHERE id = ?",
                actorId, Timestamp.from(now), ids.get(3));
        jdbc.update("UPDATE question_retention_settings SET retention_days = 1 WHERE id = 1");
        var cleaner = new QuestionRetentionService(
                repository, mock(AuditLogRepository.class), mock(UserRepository.class),
                JsonMapper.builder().build(), Clock.fixed(now, ZoneOffset.UTC)
        );

        assertEquals(2, cleaner.purgeBatch(2));
        assertEquals(2, cleaner.purgeBatch(2));
        assertEquals(0, cleaner.purgeBatch(2));

        assertEquals(ids.subList(4, 7), jdbc.queryForList(
                "SELECT id FROM question_logs WHERE user_id = ? ORDER BY id", Long.class, actorId
        ));
        var auditRows = jdbc.queryForList("""
                SELECT actor_id, before_data, after_data::text AS data FROM audit_logs
                WHERE action = 'PURGE_QUESTION_LOGS' AND created_at = ?
                """, Timestamp.from(now));
        assertEquals(2, auditRows.size());
        for (var audit : auditRows) {
            assertNull(audit.get("actor_id"));
            assertNull(audit.get("before_data"));
            var data = JsonMapper.builder().build().readTree((String) audit.get("data"));
            assertEquals(2, data.get("deletedCount").asInt());
            assertEquals(1, data.get("retentionDays").asInt());
            assertFalse(data.has("query"));
            assertFalse(data.has("maskedQuery"));
            assertFalse(audit.get("data").toString().contains("보관 검증 질문"));
        }
    }

}

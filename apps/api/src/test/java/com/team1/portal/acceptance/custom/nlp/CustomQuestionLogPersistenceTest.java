package com.team1.portal.acceptance.custom.nlp;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.nlp.client.NlpAskClient;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.domain.nlp.service.QuestionRetentionService;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@Transactional
class CustomQuestionLogPersistenceTest {
    @Autowired
    private WebApplicationContext context;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private QuestionLogRepository repository;

    @Autowired
    private QuestionRetentionService retention;

    @MockitoBean
    private NlpAskClient client;

    @MockitoBean
    private AuthSession session;

    private MockMvc mvc;
    private long userId;
    private long businessId;
    private final UUID conversationId = UUID.randomUUID();

    // 실제 HTTP·서비스·DB를 연결하되 외부 NLP 응답과 로그인만 대체하고 준비 데이터는 롤백한다.
    @BeforeEach
    void setUp() {
        String key = "excel-nlp-" + UUID.randomUUID();
        userId = jdbc.queryForObject("""
                INSERT INTO users (email, name, status, created_at, updated_at)
                VALUES (?, '시험 관리자', 'ACTIVE', now(), now()) RETURNING id
                """, Long.class, key + "@example.com");
        businessId = jdbc.queryForObject("INSERT INTO businesses (name) VALUES (?) RETURNING id", Long.class, key);
        var admin = new AuthResponse.UserInfo(
                Long.toString(userId), "test@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );
        when(session.currentUser(any())).thenReturn(new AuthResponse(admin));
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    // T030 NLP의 답 없음 결과를 HTTP로 반환하고 현재 질문·대화·점수·JSONB 및 미처리 상태를 DB에 보존한다.
    // 어떤 의도와도 비슷하지 않은 질문 - '원하는 답 없음' 기록
    @Test
    void T030_persistsNoAnswerThroughQuestionApi() throws Exception {
        when(client.ask(any())).thenReturn(new NlpAskResponse(
                "no_answer", null, List.of(), null, 0.2, List.of(),
                new NlpAskResponse.Guide("rephrase", "다시 말씀해 주세요"), "현재 [개인정보] 질문", false
        ));
        mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(questionBody("어떤 의도와도 무관한 질문")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("no_answer"))
                .andExpect(jsonPath("$.guide.kind").value("rephrase"));
        var row = jdbc.queryForMap("""
                SELECT masked_query, status, conversation_id, request_type, confidence,
                    response_snapshot ->> 'status' AS snapshot_status,
                    response_snapshot -> 'guide' ->> 'kind' AS guide_kind,
                    jsonb_typeof(intents_snapshot) AS intents_type, created_at, handled_by, handled_at
                FROM question_logs WHERE user_id = ? AND business_id = ?
                """, userId, businessId);
        assertEquals("현재 [개인정보] 질문", row.get("masked_query"));
        assertEquals("no_answer", row.get("status"));
        assertEquals(conversationId, row.get("conversation_id"));
        assertEquals("QUESTION", row.get("request_type"));
        assertEquals(0.2, row.get("confidence"));
        assertEquals("no_answer", row.get("snapshot_status"));
        assertEquals("rephrase", row.get("guide_kind"));
        assertEquals("array", row.get("intents_type"));
        assertNotNull(row.get("created_at"));
        assertNull(row.get("handled_by"));
        assertNull(row.get("handled_at"));
        mvc.perform(get("/api/admin/questions").param("businessId", Long.toString(businessId))
                        .param("status", "no_answer").param("handled", "false"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.items[0].status").value("no_answer"));
    }

    // T042 전화번호가 있는 질문도 NLP가 반환한 마스킹 원문만 저장한다. 실제 전화번호 검출은 NLP 시험 범위다.
    // 전화번호가 들어간 질문 입력 - 번호를 가린 상태로 저장
    @Test
    void T042_persistsMaskedPhoneQuestionWithoutRawNumber() throws Exception {
        String raw = "010-1234-5678 연락처를 확인해 주세요";
        String masked = "[개인정보] 연락처를 확인해 주세요";
        when(client.ask(any())).thenReturn(new NlpAskResponse(
                "pii_warning", null, List.of(), null, null, List.of(),
                new NlpAskResponse.Guide("rephrase", "개인정보를 빼고 입력해 주세요"), masked, false
        ));
        mvc.perform(post("/api/questions").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(questionBody(raw)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("pii_warning"));
        var row = jdbc.queryForMap("""
                SELECT masked_query, status, intent_key, confidence, context_used,
                    response_snapshot::text AS response, intents_snapshot::text AS intents
                FROM question_logs WHERE user_id = ? AND business_id = ?
                """, userId, businessId);
        assertEquals(masked, row.get("masked_query"));
        assertEquals("pii_warning", row.get("status"));
        assertNull(row.get("intent_key"));
        assertNull(row.get("confidence"));
        assertEquals(false, row.get("context_used"));
        assertEquals("[]", row.get("intents"));
        assertFalse(row.toString().contains("010-1234-5678"));
        var snapshot = JsonMapper.builder().build().readTree((String) row.get("response"));
        assertFalse(snapshot.has("query"));
        assertFalse(snapshot.has("masked_query"));
        mvc.perform(get("/api/admin/questions").param("businessId", Long.toString(businessId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].maskedQuery").value(masked));
    }

    // T043 기본 정책인 보관 일수 null에서는 오래된 처리 가능 기록도 정리·시스템 감사 없이 보존한다.
    // 보관 기간 기본값에서 오래된 질문 기록 - 자동 삭제되지 않음
    @Test
    void T043_keepsOldLogsWhenRetentionIsUnlimited() {
        jdbc.update("UPDATE question_retention_settings SET retention_days = null WHERE id = 1");
        Instant old = Instant.parse("2000-01-01T00:00:00Z");
        for (String status : List.of("answered", "clarify", "pii_warning", "no_answer")) {
            repository.save(entry(status, "오래된 마스킹 질문", old));
        }
        jdbc.update("UPDATE question_logs SET handled_by = ?, handled_at = ? WHERE user_id = ? AND status = 'no_answer'",
                userId, Timestamp.from(old.plusSeconds(1)), userId);
        long auditsBefore = jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE action = 'PURGE_QUESTION_LOGS'", Long.class
        );
        assertEquals(0, retention.purgeBatch(100));
        assertEquals(0, retention.purgeBatch(100));
        assertEquals(4L, jdbc.queryForObject("SELECT count(*) FROM question_logs WHERE user_id = ?", Long.class, userId));
        assertEquals(auditsBefore, jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE action = 'PURGE_QUESTION_LOGS'", Long.class
        ));
    }

    // T049 처리 여부와 무관하게 관리자 HTTP 삭제는 기록을 제거하고 삭제자·시각만 감사에 남긴다.
    // 관리자가 질문 기록 1건 삭제 - 삭제됨, 삭제자·시각 기록, 질문 내용은 기록에 없음
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void T049_deletesRecordAndRetainsMetadataOnlyAudit(boolean handled) throws Exception {
        repository.save(entry("no_answer", "삭제할 가린 질문", Instant.parse("2026-11-11T00:00:00Z")));
        long id = jdbc.queryForObject("SELECT id FROM question_logs WHERE user_id = ? AND business_id = ?",
                Long.class, userId, businessId);
        if (handled) {
            mvc.perform(post("/api/admin/questions/" + id + "/handle").header("Origin", "http://localhost:5173"))
                    .andExpect(status().isOk());
        }
        mvc.perform(delete("/api/admin/questions/" + id).header("Origin", "http://localhost:5173"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(""));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM question_logs WHERE id = ?", Long.class, id));
        var audit = jdbc.queryForMap("""
                SELECT actor_id, before_data, after_data, created_at FROM audit_logs
                WHERE target_type = 'QUESTION_LOG' AND target_id = ? AND action = 'DELETE_QUESTION'
                """, id);
        assertEquals(userId, audit.get("actor_id"));
        assertNull(audit.get("before_data"));
        assertNull(audit.get("after_data"));
        assertNotNull(audit.get("created_at"));
    }

    // HTTP 입력에는 질문과 공개 대화 UUID를 담고 내부 문맥 ID는 서버가 구성한다.
    private String questionBody(String query) {
        return JsonMapper.builder().build().writeValueAsString(java.util.Map.of(
                "businessId", Long.toString(businessId), "query", query, "conversationId", conversationId.toString()
        ));
    }

    // 보관·삭제 시험에는 마스킹된 DB 행만 준비하고 원문 저장 경로를 만들지 않는다.
    private QuestionLogRepository.Entry entry(String status, String masked, Instant createdAt) {
        return new QuestionLogRepository.Entry(
                userId, businessId, conversationId, QuestionLogRepository.RequestType.QUESTION,
                masked, status, null, null, false, "{}", "[]", createdAt
        );
    }
}

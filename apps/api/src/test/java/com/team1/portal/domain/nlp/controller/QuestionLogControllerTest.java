package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.nlp.dto.QuestionLogResponse;
import com.team1.portal.domain.nlp.dto.QuestionStatsResponse;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.nlp.service.QuestionLogService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class QuestionLogControllerTest {
    private final QuestionLogRepository repository = mock(QuestionLogRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 목록 서비스·인증 인터셉터·오류 처리기로 관리자 조회 경계를 연결한다.
    @BeforeEach
    void setUp() {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN)));
        when(repository.findAll(any())).thenReturn(new QuestionLogResponse(List.of(), 0, 20, 0, 0));
        var service = new QuestionLogService(
                repository, JsonMapper.builder().build(), Clock.systemUTC(), audits, users
        );
        mvc = MockMvcBuilders.standaloneSetup(new QuestionLogController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 목록은 마스킹된 질문·문자열 ID·당시 상태만 반환하고 과거 답변 스냅샷은 노출하지 않는다.
    @Test
    void returnsMetadataAndDefaultPageWithoutSnapshots() throws Exception {
        var item = new QuestionLogResponse.Item(
                "10", "2", "1", UUID.randomUUID(), "QUESTION", "[개인정보] 질문",
                "no_answer", null, null, false, null, null, Instant.parse("2026-11-11T00:00:00Z")
        );
        when(repository.findAll(any())).thenReturn(new QuestionLogResponse(List.of(item), 0, 20, 1, 1));

        mvc.perform(get("/api/admin/questions"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].id").value("10"))
                .andExpect(jsonPath("$.items[0].maskedQuery").value("[개인정보] 질문"))
                .andExpect(jsonPath("$.items[0].status").value("no_answer"))
                .andExpect(jsonPath("$.items[0].responseSnapshot").doesNotExist())
                .andExpect(jsonPath("$.items[0].intentsSnapshot").doesNotExist())
                .andExpect(jsonPath("$.items[0].query").doesNotExist());
        var query = ArgumentCaptor.forClass(QuestionLogQuery.class);
        verify(repository).findAll(query.capture());
        assertEquals(0, query.getValue().page());
        assertEquals(20, query.getValue().size());
        assertNull(query.getValue().requestType());
        assertNull(query.getValue().businessId());
    }

    // 사업·상태·요청 종류·페이지 조건을 함께 바인딩한다.
    @Test
    void bindsAllListFilters() throws Exception {
        mvc.perform(get("/api/admin/questions")
                        .param("businessId", "2").param("status", "no_answer")
                        .param("requestType", "NONE_SELECTED").param("handled", "false")
                        .param("page", "1").param("size", "10"))
                .andExpect(status().isOk());
        verify(repository).findAll(new QuestionLogQuery("2", "no_answer", "NONE_SELECTED", false, 1, 10));
    }

    // 잘못된 조건과 범위를 넘는 숫자는 저장소 조회 전에 필드 오류로 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {
            "page=-1", "size=0", "size=101", "page=x", "page=2147483647&size=100",
            "handled=unknown", "businessId=abc", "businessId=999999999999999999999", "status=unknown", "requestType=unknown"
    })
    void rejectsInvalidListFilters(String query) throws Exception {
        mvc.perform(get("/api/admin/questions?" + query))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(repository);
    }

    // 관리자 화면 열람 전용도 실제 관리자가 아니므로 질문 기록을 읽을 수 없다.
    @Test
    void deniesAdminViewer() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.VIEWER)));

        mvc.perform(get("/api/admin/questions"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        verifyNoInteractions(repository);
    }

    // 요청 본문 없이 처리하고 처리 결과와 저장 금지 헤더를 반환한다.
    @Test
    void handlesNoAnswerThroughHttp() throws Exception {
        when(repository.findForUpdate(10L)).thenReturn(java.util.Optional.of(
                new QuestionLogRepository.HandlingTarget(10L, "no_answer", "2", Instant.parse("2026-11-11T00:00:00Z"))));

        mvc.perform(post("/api/admin/questions/10/handle").header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("10"))
                .andExpect(jsonPath("$.handledBy").value("2"));
        verifyNoInteractions(audits, users);
    }

    // 처리 요청에는 기존 변경 API와 동일한 Origin 검사를 적용한다.
    @Test
    void rejectsChangesWithoutOrigin() throws Exception {
        mvc.perform(post("/api/admin/questions/10/handle"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        mvc.perform(delete("/api/admin/questions/10"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        verifyNoInteractions(repository, audits, users);
    }

    // 통계는 기본 30일을 집계하고 범위 밖 기간·잘못된 사업 ID는 저장소 호출 전에 거부한다.
    @Test
    void returnsStatsWithDefaultPeriodAndRejectsInvalidFilters() throws Exception {
        when(repository.stats(any(), any(), any())).thenReturn(new QuestionStatsResponse(
                Instant.parse("2026-10-12T00:00:00Z"), Instant.parse("2026-11-11T00:00:00Z"),
                new QuestionStatsResponse.Counts(3, 1, 1, 1, 0, 1, 0), List.of(), List.of()
        ));

        mvc.perform(get("/api/admin/questions/stats"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.counts.questions").value(3))
                .andExpect(jsonPath("$.counts.candidateSelected").value(1));
        var from = ArgumentCaptor.forClass(Instant.class);
        var to = ArgumentCaptor.forClass(Instant.class);
        verify(repository).stats(isNull(), from.capture(), to.capture());
        assertEquals(java.time.Duration.ofDays(30), java.time.Duration.between(from.getValue(), to.getValue()));

        mvc.perform(get("/api/admin/questions/stats").param("days", "0")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/questions/stats").param("days", "366")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/questions/stats").param("businessId", "0")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/questions/stats").param("businessId", "9999999999999999999"))
                .andExpect(status().isBadRequest());
        verify(repository, times(1)).stats(any(), any(), any());
    }

    // 실제 관리자와 관리자 화면 열람 전용 사용자를 구분해 만든다.
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo(
                "1", "test@example.com", "시험", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null))
        );
    }
}

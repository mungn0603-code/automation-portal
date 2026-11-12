package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeRevisionResponse;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeSyncResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.service.NlpKnowledgeService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class NlpKnowledgeControllerTest {
    private final NlpKnowledgeStateRepository repository = mock(NlpKnowledgeStateRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 서비스·세션·오류 처리기를 통해 지식 판 조회를 호출한다.
    @BeforeEach
    void setUp() {
        var service = new NlpKnowledgeService(
                repository, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)
        );
        mvc = MockMvcBuilders.standaloneSetup(new NlpKnowledgeController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 관리자가 DB 원본 판과 변경 시각을 조회한다.
    @Test
    void returnsCurrentKnowledgeRevision() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN)));
        when(repository.find()).thenReturn(new NlpKnowledgeRevisionResponse(1, Instant.parse("2026-11-11T00:00:00Z")));

        mvc.perform(get("/api/admin/nlp/knowledge"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.updatedAt").value("2026-11-11T00:00:00Z"));
    }

    // 관리자가 원본 판과 마지막 확인된 실패 상태·다음 시도 시각을 조회한다.
    @Test
    void returnsSyncStatus() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN)));
        when(repository.findSyncStatus()).thenReturn(new NlpKnowledgeSyncResponse(
                12, "FAILED", 11L, 1, "UNAUTHORIZED", Instant.EPOCH, Instant.EPOCH.plusSeconds(60)
        ));
        mvc.perform(get("/api/admin/nlp/knowledge/sync"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.revision").value(12))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.nlpRevision").value(11))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.attempts").value(1))
                .andExpect(jsonPath("$.checkedAt").value("1970-01-01T00:00:00Z"))
                .andExpect(jsonPath("$.nextAttemptAt").value("1970-01-01T00:01:00Z"));
        verify(repository).findSyncStatus();
        verifyNoMoreInteractions(repository);
    }

    // 관리자 재시도는 원본 판을 증가시키지 않고 빈 202 응답으로 예약만 확인한다.
    @Test
    void acceptsRetryWithoutChangingRevision() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN)));
        mvc.perform(post("/api/admin/nlp/knowledge/retry").header("Origin", "http://localhost:5173"))
                .andExpect(status().isAccepted()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().string(""));
        verify(repository).retry(Instant.EPOCH);
        verify(repository, never()).advance(any());
    }

    // 관리자 화면 열람 전용에는 원본 지식 관리 권한을 부여하지 않는다.
    @Test
    void deniesAdminViewerBeforeReadingRevision() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.VIEWER)));

        mvc.perform(get("/api/admin/nlp/knowledge"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(get("/api/admin/nlp/knowledge/sync"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/nlp/knowledge/retry").header("Origin", "http://localhost:5173"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(repository);
    }

    // 실제 관리자와 관리자 화면 열람 전용을 구분한 계정을 만든다.
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo(
                "1", "test@example.com", "시험", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null))
        );
    }
}

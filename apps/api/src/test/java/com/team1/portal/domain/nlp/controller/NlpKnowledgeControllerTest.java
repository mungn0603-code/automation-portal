package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeRevisionResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.service.NlpKnowledgeService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class NlpKnowledgeControllerTest {
    private final NlpKnowledgeStateRepository repository = mock(NlpKnowledgeStateRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 서비스·세션·오류 처리기를 통해 지식 판 조회를 호출한다.
    @BeforeEach
    void setUp() {
        var service = new NlpKnowledgeService(repository);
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

    // 관리자 화면 열람 전용에는 원본 지식 관리 권한을 부여하지 않는다.
    @Test
    void deniesAdminViewerBeforeReadingRevision() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.VIEWER)));

        mvc.perform(get("/api/admin/nlp/knowledge"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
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

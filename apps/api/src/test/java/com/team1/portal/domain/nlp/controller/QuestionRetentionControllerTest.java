package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.nlp.dto.QuestionRetentionResponse;
import com.team1.portal.domain.nlp.repository.QuestionRetentionRepository;
import com.team1.portal.domain.nlp.service.QuestionRetentionService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class QuestionRetentionControllerTest {
    private final QuestionRetentionRepository repository = mock(QuestionRetentionRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final Instant now = Instant.parse("2026-11-11T00:00:00Z");
    private MockMvc mvc;

    // 실제 서비스와 세션·Origin 검사로 설정 API의 진입 경로를 구성한다.
    @BeforeEach
    void setUp() {
        var service = new QuestionRetentionService(
                repository, audits, users, JsonMapper.builder().build(), Clock.fixed(now, ZoneOffset.UTC)
        );
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN)));
        mvc = MockMvcBuilders.standaloneSetup(new QuestionRetentionController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 삭제 안 함 조회와 양수 설정 저장을 JSON 바인딩·응답·감사까지 연결한다.
    @Test
    void readsAndUpdatesRetentionThroughHttp() throws Exception {
        var initial = new QuestionRetentionResponse(0, null, null, now);
        when(repository.find(false)).thenReturn(initial);
        when(repository.find(true)).thenReturn(initial);
        when(repository.update(30, 1L, now)).thenReturn(new QuestionRetentionResponse(1, 30, "1", now));
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));

        mvc.perform(get("/api/admin/questions/retention"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.retentionDays").isEmpty());
        mvc.perform(put("/api/admin/questions/retention").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":0,\"retentionDays\":30}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.retentionDays").value(30)).andExpect(jsonPath("$.updatedBy").value("1"));
        verify(audits).save(any());
    }

    // 같은 설정은 정보를 유지하고 오래된 버전은 무변경 요청이라도 409로 거부한다.
    @Test
    void preservesUnchangedSettingAndRejectsStaleVersion() throws Exception {
        var current = new QuestionRetentionResponse(2, null, "1", now);
        when(repository.find(true)).thenReturn(current);
        mvc.perform(put("/api/admin/questions/retention").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":2,\"retentionDays\":null}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
        mvc.perform(put("/api/admin/questions/retention").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":1,\"retentionDays\":null}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        verify(repository, never()).update(any(), anyLong(), any());
        verifyNoInteractions(audits, users);
    }

    // 누락·음수 버전과 0 이하·정수 범위 밖 보관 일수는 저장 전에 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"version\":-1}", "{\"version\":0,\"retentionDays\":0}",
            "{\"version\":0,\"retentionDays\":-1}", "{\"version\":0,\"retentionDays\":2147483648}"
    })
    void rejectsInvalidSettings(String body) throws Exception {
        mvc.perform(put("/api/admin/questions/retention").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(repository, audits, users);
    }

    // 비관리자는 보관 설정을 조회하거나 변경할 수 없다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"LEADER", "ASSIGNEE", "VIEWER"})
    void restrictsSettingsToAdministrators(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(role)));
        mvc.perform(get("/api/admin/questions/retention")).andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/questions/retention").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(repository, audits, users);
    }

    // 설정을 변경하는 관리자 요청에도 기존 Origin 검사를 적용한다.
    @Test
    void requiresOriginForChanges() throws Exception {
        mvc.perform(put("/api/admin/questions/retention").contentType("application/json").content("{\"version\":0}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        verifyNoInteractions(repository, audits, users);
    }

    // 기존 관리자 화면 열람 전용 범위도 실제 관리자 역할과 구분한다.
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo(
                "1", "test@example.com", "시험", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null))
        );
    }
}

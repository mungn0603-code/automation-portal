package com.team1.portal.domain.audit;

import com.team1.portal.domain.audit.controller.AuditLogController;
import com.team1.portal.domain.audit.dto.AuditLogQuery;
import com.team1.portal.domain.audit.dto.AuditLogResponse;
import com.team1.portal.domain.audit.repository.AuditLogReadRepository;
import com.team1.portal.domain.audit.service.AuditLogReadService;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuditLogControllerTest {
    private final AuditLogReadRepository repository = mock(AuditLogReadRepository.class);
    private final AuditLogReadService service = new AuditLogReadService(new TaskReadPolicy(), repository);
    private final MockMvc mvc =
            MockMvcBuilders.standaloneSetup(new AuditLogController(service))
                    .setControllerAdvice(new GlobalExceptionHandler())
                    .build();

    // 필터와 기본 페이지를 조회에 전달하고 감사 원문 없이 응답한다.
    @Test
    void listsAuditMetadataForAdmin() throws Exception {
        Instant from = Instant.parse("2026-11-20T00:00:00Z");
        Instant to = Instant.parse("2026-11-21T00:00:00Z");
        var query = new AuditLogQuery("COURSE_UPDATE", "COURSE", 7L, from, to, 0, 20);
        var entry = new AuditLogResponse.Entry(
                "11", AuditLogResponse.Source.AUDIT_LOG, "1", "COURSE_UPDATE", "COURSE", "7", from
        );
        when(repository.findPage(query)).thenReturn(new AuditLogResponse(List.of(entry), 0, 20, 1, 1));
        mvc.perform(get("/api/admin/audit-logs")
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, user(UserRoleType.ADMIN, null))
                        .param("action", "COURSE_UPDATE").param("targetType", "COURSE").param("targetId", "7")
                        .param("from", from.toString()).param("to", to.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.items[0].actorId").value("1"))
                .andExpect(jsonPath("$.items[0].source").value("AUDIT_LOG"))
                .andExpect(jsonPath("$.items[0].beforeData").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.items[0].afterData").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    // 관리자 화면 열람 전용 권한으로는 감사 기록을 읽을 수 없다.
    @Test
    void deniesAdminViewer() throws Exception {
        mvc.perform(get("/api/admin/audit-logs").requestAttr(AuthenticationInterceptor.CURRENT_USER,
                        user(UserRoleType.VIEWER, ViewerTargetRole.ADMIN)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        verifyNoInteractions(repository);
    }

    // 같거나 역전된 시간 범위는 종료 시각의 입력 오류로 응답한다.
    @ParameterizedTest
    @ValueSource(strings = {"2026-11-20T00:00:00Z", "2026-11-19T23:59:59Z"})
    void rejectsNonIncreasingTimeRange(String to) throws Exception {
        mvc.perform(get("/api/admin/audit-logs")
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, user(UserRoleType.ADMIN, null))
                        .param("from", "2026-11-20T00:00:00Z").param("to", to))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("to"));
        verifyNoInteractions(repository);
    }

    // 대상 종류 없는 ID 필터는 저장소에서 조회하기 전에 거부한다.
    @Test
    void rejectsTargetIdWithoutType() throws Exception {
        mvc.perform(get("/api/admin/audit-logs")
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, user(UserRoleType.ADMIN, null))
                        .param("targetId", "7"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("targetType"));
        verifyNoInteractions(repository);
    }

    // 활성 계정의 역할 하나를 만든다.
    private AuthResponse.UserInfo user(UserRoleType role, ViewerTargetRole viewer) {
        return new AuthResponse.UserInfo(
                "1", "admin@example.test", "검증 사용자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, null, null, viewer, null))
        );
    }
}

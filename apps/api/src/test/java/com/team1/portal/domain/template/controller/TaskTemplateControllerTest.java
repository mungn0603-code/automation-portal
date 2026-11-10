package com.team1.portal.domain.template.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.template.service.TaskTemplateService;
import com.team1.portal.domain.template.dto.TemplateResponse;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TaskTemplateControllerTest {
    private final TaskTemplateService service = mock(TaskTemplateService.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;
    private static final String BODY = """
            {"businessId":"1","areaId":"2","templateKey":"T1","title":"업무",
             "referenceType":"COURSE_START","defaultOffsetDays":0}
            """;

    @BeforeEach
    void setUp() {
        var user = new AuthResponse.UserInfo("3", "test@example.com", "관리자", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        when(session.currentUser(any())).thenReturn(new AuthResponse(user));
        mvc = MockMvcBuilders.standaloneSetup(new TaskTemplateController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 세션이 없으면 업무 서비스까지 도달하지 않음
    @Test
    void unauthenticatedRequestIsRejected() throws Exception {
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/admin/templates").param("businessId", "1"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        verifyNoInteractions(service);
    }

    // 변경 Origin이 없으면 등록하지 않음
    @Test
    void missingOriginIsRejected() throws Exception {
        mvc.perform(post("/api/admin/templates").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        verifyNoInteractions(service);
    }

    // T023: 승인 대기 계정은 목록을 조회할 수 없음
    // 승인 대기 계정이 업무 API 호출 - 거부 (업무 화면 접근 불가)
    @Test
    void T023_pendingAccountIsRejected() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(new AuthResponse.UserInfo(
                "3", "test@example.com", "대기", UserStatus.PENDING, null, List.of(), List.of())));
        mvc.perform(get("/api/admin/templates").param("businessId", "1"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("APPROVAL_REQUIRED"));
        verifyNoInteractions(service);
    }

    // 공백 이름과 미지원 연결값은 필드 오류로 반환
    @Test
    void rejectsBlankTitleAndUnsupportedLinks() throws Exception {
        for (String body : List.of(BODY.replace("업무", " "),
                BODY.replace("\"defaultOffsetDays\":0", "\"defaultOffsetDays\":0,\"tagIds\":[\"1\"]"),
                BODY.replace("\"defaultOffsetDays\":0", "\"defaultOffsetDays\":0,\"documentIds\":[\"1\"]"))) {
            mvc.perform(post("/api/admin/templates").header("Origin", "http://localhost:5173")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fieldErrors").isNotEmpty());
        }
        verifyNoInteractions(service);
    }

    // enum 오타와 필수 기준일 누락은 저장 전에 차단
    @Test
    void rejectsInvalidReferenceType() throws Exception {
        for (String body : List.of(BODY.replace("COURSE_START", "UNKNOWN"),
                BODY.replace("\"referenceType\":\"COURSE_START\",", ""))) {
            mvc.perform(post("/api/admin/templates").header("Origin", "http://localhost:5173")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        verifyNoInteractions(service);
    }

    // 등록 응답의 문자열 ID·활성 상태·Location 계약 확인
    @Test
    void createsResourceWithLocation() throws Exception {
        var info = new TemplateResponse.TemplateInfo("11", "1", "T1", "2", "업무", null,
                ReferenceType.COURSE_START, 0, null, null, null, null, null,
                false, 0, 1, true, 0, List.of(), List.of());
        when(service.create(any(), any())).thenReturn(new TemplateResponse(info));
        mvc.perform(post("/api/admin/templates").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated()).andExpect(header().string("Location", "/api/admin/templates/11"))
                .andExpect(jsonPath("$.template.id").value("11"))
                .andExpect(jsonPath("$.template.isActive").value(true))
                .andExpect(jsonPath("$.template.version").value(0));
    }

    // 숫자가 아닌 페이지 입력은 내부 오류 대신 400 반환
    @Test
    void invalidPageTypeIsValidationError() throws Exception {
        mvc.perform(get("/api/admin/templates").param("businessId", "1").param("page", "abc"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("page"));
        verifyNoInteractions(service);
    }
}

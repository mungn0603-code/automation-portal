package com.team1.portal.domain.business;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.controller.BusinessManagementController;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.business.service.BusinessManagementService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.*;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.sql.SQLException;
import java.time.*;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BusinessManagementControllerTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final Business business = new Business("기존 사업", 0, true);
    private MockMvc mvc;
    private static final String OVERSIZED_NAME = "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx";
    private static final String BODY = "{\"name\":\"  새 사업  \",\"sortOrder\":3,\"isActive\":false}";

    // 실제 서비스·인증·DTO 검증을 연결하고 저장소만 대체한다.
    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(business, "id", 1L);
        when(businesses.findLockedById(1L)).thenReturn(Optional.of(business));
        when(businesses.saveAndFlush(any())).thenAnswer(call -> {
            Business saved = call.getArgument(0);
            if (saved.getId() == null) {
                ReflectionTestUtils.setField(saved, "id", 2L);
            }
            return saved;
        });
        when(users.getReferenceById(1L)).thenReturn(new User("admin@example.com", "관리자", UserStatus.ACTIVE, null));
        when(session.currentUser(any())).thenReturn(user(UserRoleType.ADMIN, UserStatus.ACTIVE));
        var service = new BusinessManagementService(businesses, users, audits, JsonMapper.builder().build(),
                Clock.fixed(Instant.parse("2026-11-18T00:00:00Z"), ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new BusinessManagementController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 생성과 이름·순서·숨김 변경은 정규화한 설정·실제 관리자 감사를 반환한다.
    @Test
    void createsAndUpdatesBusinessSettingsWithAudit() throws Exception {
        mvc.perform(post("/api/admin/businesses").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.business.name").value("새 사업"))
                .andExpect(jsonPath("$.business.courseCount").value(0));
        mvc.perform(put("/api/admin/businesses/1").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY.replace("{", "{\"version\":0,")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.business.isActive").value(false))
                .andExpect(jsonPath("$.business.sortOrder").value(3));
        assertEquals("새 사업", business.getName());
        var saved = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits, times(2)).saveAndFlush(saved.capture());
        assertEquals(List.of("BUSINESS_CREATE", "BUSINESS_UPDATE"), saved.getAllValues().stream().map(AuditLog::getAction).toList());
        assertTrue(saved.getAllValues().stream().allMatch(log -> log.getAfterData().contains("ADMIN")));
    }

    // 무변경은 저장·감사를 생략하지만 오래된 버전과 중복 이름은 거부한다.
    @Test
    void keepsNoOpAndRejectsStaleOrDuplicateUpdates() throws Exception {
        String unchanged = "{\"version\":0,\"name\":\"기존 사업\",\"sortOrder\":0,\"isActive\":true}";
        mvc.perform(put("/api/admin/businesses/1").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(unchanged)).andExpect(status().isOk());
        verify(businesses, never()).saveAndFlush(any());
        verifyNoInteractions(audits);
        mvc.perform(put("/api/admin/businesses/1").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(unchanged.replace("version\":0", "version\":1")))
                .andExpect(status().isConflict());
        var hidden = new Business("다른 사업", 2, false);
        ReflectionTestUtils.setField(hidden, "id", 3L);
        when(businesses.findByName("새 사업")).thenReturn(Optional.of(hidden));
        mvc.perform(post("/api/admin/businesses").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isConflict());
    }

    // 사전 조회 뒤 생기는 동시 이름 충돌도 DB 제약 이름을 확인해 409로 반환한다.
    @Test
    void mapsConcurrentNameCollisionWithoutMaskingOtherIntegrityErrors() throws Exception {
        doThrow(new DataIntegrityViolationException("duplicate",
                new ConstraintViolationException("duplicate", new SQLException("duplicate", "23505"), "businesses_name_key")))
                .when(businesses).saveAndFlush(any());
        mvc.perform(post("/api/admin/businesses").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isConflict());
        doThrow(new DataIntegrityViolationException("other")).when(businesses).saveAndFlush(any());
        mvc.perform(post("/api/admin/businesses").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isInternalServerError());
        verifyNoInteractions(audits);
    }

    // 관리 목록은 숨긴 항목도 포함하며 상태 필터와 과정 집계를 연결한다.
    @ParameterizedTest
    @CsvSource({"all,2", "active,1", "inactive,1"})
    void filtersBusinessSettingsAndIncludesCourseCounts(String state, int total) throws Exception {
        var hidden = new Business("숨김", 1, false);
        ReflectionTestUtils.setField(hidden, "id", 2L);
        when(businesses.findAllByOrderBySortOrderAscIdAsc()).thenReturn(List.of(business, hidden));
        var count = mock(BusinessRepository.Usage.class);
        when(count.getBusinessId()).thenReturn(state.equals("inactive") ? 2L : 1L);
        when(count.getCourseCount()).thenReturn(4L);
        when(count.getInUse()).thenReturn(true);
        when(businesses.findUsage(any())).thenReturn(List.of(count));
        mvc.perform(get("/api/admin/businesses").param("state", state))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(total))
                .andExpect(jsonPath("$.items[0].courseCount").value(4))
                .andExpect(jsonPath("$.items[0].isInUse").value(true));
    }

    // 공백 이름·음수 순서·필수 값 누락·미지원 속성은 저장 전 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"name\":\" \",\"sortOrder\":0,\"isActive\":true}",
            "{\"name\":\"사업\",\"sortOrder\":-1,\"isActive\":true}",
            "{\"name\":\"사업\",\"sortOrder\":0,\"isActive\":true,\"version\":0}",
            "{\"name\":\"" + OVERSIZED_NAME + "\",\"sortOrder\":0,\"isActive\":true}",
            "{\"name\":\"사업\",\"sortOrder\":0,\"isActive\":true,\"unknown\":true}",
            "{\"name\":\"사업\",\"sortOrder\":0,\"isActive\":null}",
            "{\"name\":\"사업\",\"sortOrder\":0}"})
    void rejectsInvalidInputsBeforePersistence(String body) throws Exception {
        var create = mvc.perform(post("/api/admin/businesses").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        var update = mvc.perform(put("/api/admin/businesses/1").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(body.contains("\"version\"")
                                ? body.replace("version\":0", "version\":-1")
                                : body.replace("{", "{\"version\":0,")))
                .andExpect(status().isBadRequest());
        if (body.contains("\"isActive\":null") || body.equals("{\"name\":\"사업\",\"sortOrder\":0}")) {
            for (var result : List.of(create, update)) {
                result.andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                        .andExpect(jsonPath("$.message").value("입력값을 확인해 주세요."))
                        .andExpect(jsonPath("$.fieldErrors[0].field").value("isActive"))
                        .andExpect(jsonPath("$.fieldErrors[0].message").value("활성 여부는 필수입니다."));
            }
        }
        verifyNoInteractions(businesses, users, audits);
    }

    // 과정 수가 0이어도 다른 참조가 있으면 삭제를 막고 미사용 사업만 감사와 함께 제거한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletesOnlyUnusedBusinessAndPreservesAudit(boolean used) throws Exception {
        var usage = mock(BusinessRepository.Usage.class);
        when(usage.getBusinessId()).thenReturn(1L);
        when(usage.getInUse()).thenReturn(used);
        when(businesses.findUsage(List.of(1L))).thenReturn(List.of(usage));
        var result = mvc.perform(delete("/api/admin/businesses/1").param("version", "0")
                .header("Origin", "http://localhost:5173"));
        if (used) {
            result.andExpect(status().isConflict());
            verify(businesses, never()).delete(any());
            verifyNoInteractions(audits);
        } else {
            result.andExpect(status().isOk()).andExpect(jsonPath("$.businessId").value("1"))
                    .andExpect(header().string("Cache-Control", "no-store"));
            var order = inOrder(businesses, audits);
            order.verify(businesses).findLockedById(1L);
            order.verify(businesses).findUsage(List.of(1L));
            order.verify(businesses).delete(business);
            var saved = ArgumentCaptor.forClass(AuditLog.class);
            order.verify(audits).saveAndFlush(saved.capture());
            assertEquals("BUSINESS_DELETE", saved.getValue().getAction());
            assertTrue(saved.getValue().getBeforeData().contains("기존 사업"));
            assertTrue(saved.getValue().getAfterData().contains("ADMIN"));
        }
    }

    // 삭제 직전 새 참조가 생긴 경우도 FK 오류를 409로 바꾸고 감사를 남기지 않는다.
    @Test
    void rejectsForeignKeyRaceWithoutMaskingOtherIntegrityErrors() throws Exception {
        doNothing().doThrow(new DataIntegrityViolationException("referenced",
                new ConstraintViolationException("referenced", new SQLException("referenced", "23503"), "new_reference_fk")))
                .when(businesses).flush();
        mvc.perform(delete("/api/admin/businesses/1").param("version", "0").header("Origin", "http://localhost:5173"))
                .andExpect(status().isConflict());
        verifyNoInteractions(audits);
        doNothing().doThrow(new DataIntegrityViolationException("other")).when(businesses).flush();
        mvc.perform(delete("/api/admin/businesses/1").param("version", "0").header("Origin", "http://localhost:5173"))
                .andExpect(status().isInternalServerError());
    }

    // 누락·음수·형식 오류 버전과 오래된 버전·없는 사업을 삭제 전에 구분한다.
    @ParameterizedTest
    @CsvSource({"1,-1,400", "1,abc,400", "1,,400", "abc,0,400", "1,1,409", "99,0,404"})
    void rejectsInvalidDeleteTargetsBeforeMutation(String id, String version, int expected) throws Exception {
        var request = delete("/api/admin/businesses/" + id).header("Origin", "http://localhost:5173");
        if (version != null) {
            request.param("version", version);
        }
        mvc.perform(request).andExpect(status().is(expected));
        verify(businesses, never()).delete(any());
        verifyNoInteractions(audits);
    }

    // 관리자 외 역할·대기·비활성 계정은 관리 조회와 변경 모두 차단한다.
    @ParameterizedTest
    @CsvSource({"LEADER,ACTIVE", "ASSIGNEE,ACTIVE", "VIEWER,ACTIVE", "ADMIN,PENDING", "ADMIN,INACTIVE"})
    void deniesUnauthorizedListAndWrite(UserRoleType role, UserStatus status) throws Exception {
        when(session.currentUser(any())).thenReturn(user(role, status));
        mvc.perform(get("/api/admin/businesses")).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/businesses").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isForbidden());
        mvc.perform(put("/api/admin/businesses/1").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY.replace("{", "{\"version\":0,")))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/admin/businesses/1").param("version", "0")
                        .header("Origin", "http://localhost:5173")).andExpect(status().isForbidden());
        verifyNoInteractions(businesses, users, audits);
    }

    // 없는 사업·잘못된 상태·Origin·미인증 요청은 각각 공통 오류를 유지한다.
    @Test
    void preservesBoundaryAndAuthenticationErrors() throws Exception {
        mvc.perform(get("/api/admin/businesses").param("state", "unknown")).andExpect(status().isBadRequest());
        mvc.perform(put("/api/admin/businesses/99").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY.replace("{", "{\"version\":0,")))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/admin/businesses/1").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/businesses").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/admin/businesses/1").param("version", "0")).andExpect(status().isForbidden());
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/admin/businesses")).andExpect(status().isUnauthorized());
        verifyNoInteractions(audits);
    }

    // 현재 역할과 계정 상태를 지정한 인증 응답을 만든다.
    private AuthResponse user(UserRoleType role, UserStatus status) {
        return new AuthResponse(new AuthResponse.UserInfo("1", "admin@example.com", "관리자", status, null,
                List.of(), List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null))));
    }
}

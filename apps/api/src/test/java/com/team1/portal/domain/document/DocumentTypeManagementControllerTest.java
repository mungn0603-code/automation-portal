package com.team1.portal.domain.document;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.document.controller.DocumentTypeManagementController;
import com.team1.portal.domain.document.controller.DocumentController;
import com.team1.portal.domain.document.service.DocumentService;
import com.team1.portal.domain.document.dto.DocumentResponse;
import com.team1.portal.domain.document.dto.DocumentTypeResponse.DocumentTypeInfo;
import com.team1.portal.domain.document.repository.DocumentTypeRepository;
import com.team1.portal.domain.document.service.DocumentTypeManagementService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.time.*;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DocumentTypeManagementControllerTest {
    private static final String BASE = "/api/admin/document-types";
    private static final String ORIGIN = "http://localhost:5173";
    private static final String OVERSIZED_NAME = "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx";
    private static final String BODY = "{\"name\":\"  새 종류  \",\"sortOrder\":3,\"isActive\":false}";
    private final DocumentTypeRepository types = mock(DocumentTypeRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final DocumentService documents = mock(DocumentService.class);
    private final AuthSession session = mock(AuthSession.class);
    private final DocumentTypeInfo current = new DocumentTypeInfo("1", "기존 종류", 0, true, 0, 2, true);
    private MockMvc mvc;

    // 실제 서비스와 인증 인터셉터를 사용하고 저장소 경계만 대체한다.
    @BeforeEach
    void setUp() {
        when(types.findLocked(1L)).thenReturn(Optional.of(current));
        when(types.create("새 종류", 3, false))
                .thenReturn(new DocumentTypeInfo("2", "새 종류", 3, false, 0, 0, false));
        when(types.update(anyLong(), anyLong(), anyString(), anyInt(), anyBoolean())).thenReturn(true);
        when(users.getReferenceById(1L)).thenReturn(new User("admin@example.com", "관리자", UserStatus.ACTIVE, null));
        when(session.currentUser(any())).thenReturn(user(UserRoleType.ADMIN, UserStatus.ACTIVE));
        var service = new DocumentTypeManagementService(types, users, audits, JsonMapper.builder().build(),
                Clock.fixed(Instant.parse("2026-11-18T00:00:00Z"), ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new DocumentTypeManagementController(service), new DocumentController(documents))
                .addInterceptors(new AuthenticationInterceptor(session, List.of(ORIGIN)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 정규화한 이름과 수정 버전·문서 수를 반환하고 실제 관리자 감사를 남긴다.
    @Test
    void createsAndUpdatesSettingsWithoutReplacingDocumentLinks() throws Exception {
        mvc.perform(post(BASE).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.documentType.name").value("새 종류"))
                .andExpect(jsonPath("$.documentType.version").value(0));
        mvc.perform(put(BASE + "/1").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("{", "{\"version\":0,")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.documentType.id").value("1"))
                .andExpect(jsonPath("$.documentType.version").value(1))
                .andExpect(jsonPath("$.documentType.documentCount").value(2))
                .andExpect(jsonPath("$.documentType.isInUse").value(true));
        var saved = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits, times(2)).saveAndFlush(saved.capture());
        assertEquals(List.of("DOCUMENT_TYPE_CREATE", "DOCUMENT_TYPE_UPDATE"),
                saved.getAllValues().stream().map(AuditLog::getAction).toList());
        assertTrue(saved.getAllValues().stream().allMatch(log -> log.getAfterData().contains("ADMIN")));
        assertTrue(saved.getAllValues().get(1).getBeforeData().contains("기존 종류"));
    }

    // 상태 필터를 저장소에 전달하고 관리 목록에는 버전·삭제 문서 포함 집계를 제공한다.
    @ParameterizedTest
    @ValueSource(strings = {"all", "active", "inactive"})
    void listsManagementSettingsWithUsage(String state) throws Exception {
        when(types.list(state)).thenReturn(List.of(current));
        mvc.perform(get(BASE + "/management").param("state", state)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].documentCount").value(2))
                .andExpect(jsonPath("$.items[0].version").value(0));
        verify(types).list(state);
    }

    // 기존 활성 종류 선택 경로와 신규 전체 관리 목록은 서로 다른 응답을 유지한다.
    @Test
    void preservesExistingSelectionEndpointAndDefaultManagementState() throws Exception {
        when(documents.types(any())).thenReturn(List.of(new DocumentResponse.Type("1", "기존 종류")));
        when(types.list("all")).thenReturn(List.of(current));
        mvc.perform(get(BASE)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].name").value("기존 종류"))
                .andExpect(jsonPath("$.items[0].version").doesNotExist());
        mvc.perform(get(BASE + "/management")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].version").value(0));
        verify(types).list("all");
    }

    // 무변경은 버전·감사를 유지하고 구버전·숨긴 이름 충돌은 저장 전에 거부한다.
    @Test
    void preservesNoOpAndRejectsStaleAndDuplicateRequests() throws Exception {
        String body = "{\"version\":0,\"name\":\"기존 종류\",\"sortOrder\":0,\"isActive\":true}";
        mvc.perform(put(BASE + "/1").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.documentType.version").value(0));
        mvc.perform(put(BASE + "/1").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("version\":0", "version\":1"))).andExpect(status().isConflict());
        when(types.nameExists("새 종류", null)).thenReturn(true);
        mvc.perform(post(BASE).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict());
        verify(types, never()).update(anyLong(), anyLong(), anyString(), anyInt(), anyBoolean());
        verifyNoInteractions(audits);
    }

    // 동시 중복·조건부 갱신 실패는 409이며 다른 무결성 오류는 감추지 않는다.
    @Test
    void handlesWriteConflictsWithoutMaskingOtherIntegrityErrors() throws Exception {
        when(types.create(anyString(), anyInt(), anyBoolean())).thenThrow(new DuplicateKeyException("duplicate"));
        mvc.perform(post(BASE).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict());
        when(types.update(anyLong(), anyLong(), anyString(), anyInt(), anyBoolean())).thenReturn(false);
        mvc.perform(put(BASE + "/1").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("{", "{\"version\":0,"))).andExpect(status().isConflict());
        when(types.update(anyLong(), anyLong(), anyString(), anyInt(), anyBoolean()))
                .thenThrow(new DuplicateKeyException("duplicate"));
        mvc.perform(put(BASE + "/1").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("{", "{\"version\":0,"))).andExpect(status().isConflict());
        doThrow(new DataIntegrityViolationException("other")).when(types).create(anyString(), anyInt(), anyBoolean());
        mvc.perform(post(BASE).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isInternalServerError());
        verifyNoInteractions(audits);
    }

    // 누락·공백·음수·지원하지 않는 필드는 저장 전에 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"name\":\" \",\"sortOrder\":0,\"isActive\":true}",
            "{\"name\":\"종류\",\"sortOrder\":-1,\"isActive\":true}",
            "{\"name\":\"종류\",\"sortOrder\":0,\"isActive\":null}",
            "{\"name\":\"" + OVERSIZED_NAME + "\",\"sortOrder\":0,\"isActive\":true}",
            "{\"name\":\"종류\",\"sortOrder\":0,\"isActive\":true,\"unknown\":true}"})
    void rejectsInvalidInputsBeforePersistence(String body) throws Exception {
        mvc.perform(post(BASE).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest());
        mvc.perform(put(BASE + "/1").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("{", "{\"version\":0,"))).andExpect(status().isBadRequest());
        verifyNoInteractions(types, users, audits);
    }

    // ID·버전 경계·대상 없음·상태 오류를 각각 저장 전 구분한다.
    @Test
    void rejectsBoundaryAndMissingTargets() throws Exception {
        String body = BODY.replace("{", "{\"version\":0,");
        for (String id : List.of("abc", "0", "9223372036854775808")) {
            mvc.perform(put(BASE + "/" + id).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(put(BASE + "/99").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNotFound());
        mvc.perform(put(BASE + "/1").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("version\":0", "version\":-1"))).andExpect(status().isBadRequest());
        mvc.perform(put(BASE + "/1").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isBadRequest());
        mvc.perform(get(BASE + "/management").param("state", "unknown")).andExpect(status().isBadRequest());
        verifyNoInteractions(audits);
    }

    // 삭제 표시 문서도 사용 중으로 처리하고 미사용 종류만 감사와 함께 제거한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletesOnlyUnusedKindAndPreservesAudit(boolean used) throws Exception {
        when(types.findLocked(1L)).thenReturn(Optional.of(
                new DocumentTypeInfo("1", "기존 종류", 0, false, 0, used ? 1 : 0, used)));
        when(types.delete(1L, 0L)).thenReturn(true);
        var result = mvc.perform(delete(BASE + "/1").param("version", "0").header("Origin", ORIGIN));
        if (used) {
            result.andExpect(status().isConflict());
            verify(types, never()).delete(anyLong(), anyLong());
            verifyNoInteractions(audits);
        } else {
            result.andExpect(status().isOk()).andExpect(jsonPath("$.documentTypeId").value("1"))
                    .andExpect(header().string("Cache-Control", "no-store"));
            var saved = ArgumentCaptor.forClass(AuditLog.class);
            var order = inOrder(types, audits);
            order.verify(types).findLocked(1L);
            order.verify(types).delete(1L, 0L);
            order.verify(audits).saveAndFlush(saved.capture());
            assertEquals("DOCUMENT_TYPE_DELETE", saved.getValue().getAction());
            assertTrue(saved.getValue().getBeforeData().contains("기존 종류"));
            assertTrue(saved.getValue().getAfterData().contains("ADMIN"));
        }
    }

    // 조건부 삭제 실패·새 문서 FK 경합은 409이며 다른 무결성 오류는 보존한다.
    @Test
    void rejectsDeleteRacesWithoutMaskingOtherIntegrityErrors() throws Exception {
        when(types.findLocked(1L)).thenReturn(Optional.of(
                new DocumentTypeInfo("1", "기존 종류", 0, true, 0, 0, false)));
        when(types.delete(1L, 0L)).thenReturn(false);
        mvc.perform(delete(BASE + "/1").param("version", "0").header("Origin", ORIGIN))
                .andExpect(status().isConflict());
        doThrow(new DataIntegrityViolationException("referenced", new SQLException("fk", "23503")))
                .when(types).delete(1L, 0L);
        mvc.perform(delete(BASE + "/1").param("version", "0").header("Origin", ORIGIN))
                .andExpect(status().isConflict());
        doThrow(new DataIntegrityViolationException("other", new SQLException("check", "23514")))
                .when(types).delete(1L, 0L);
        mvc.perform(delete(BASE + "/1").param("version", "0").header("Origin", ORIGIN))
                .andExpect(status().isInternalServerError());
        verifyNoInteractions(audits);
    }

    // 누락·음수·문자 버전과 잘못된 ID·구버전·없는 대상을 삭제 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"1,-1,400", "1,abc,400", "1,,400", "abc,0,400", "1,1,409", "99,0,404"})
    void validatesDeleteTargetsBeforeMutation(String id, String version, int expected) throws Exception {
        var request = delete(BASE + "/" + id).header("Origin", ORIGIN);
        if (version != null) {
            request.param("version", version);
        }
        mvc.perform(request).andExpect(status().is(expected));
        verify(types, never()).delete(anyLong(), anyLong());
        verifyNoInteractions(audits);
    }

    // 관리자 외 역할과 대기·비활성 계정은 관리 조회와 쓰기를 차단한다.
    @ParameterizedTest
    @CsvSource({"LEADER,ACTIVE", "ASSIGNEE,ACTIVE", "VIEWER,ACTIVE", "ADMIN,PENDING", "ADMIN,INACTIVE"})
    void deniesUnauthorizedListAndWrite(UserRoleType role, UserStatus status) throws Exception {
        when(session.currentUser(any())).thenReturn(user(role, status));
        mvc.perform(get(BASE + "/management")).andExpect(status().isForbidden());
        mvc.perform(post(BASE).header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        mvc.perform(put(BASE + "/1").header("Origin", ORIGIN).contentType(MediaType.APPLICATION_JSON)
                        .content(BODY.replace("{", "{\"version\":0,"))).andExpect(status().isForbidden());
        mvc.perform(delete(BASE + "/1").param("version", "0").header("Origin", ORIGIN))
                .andExpect(status().isForbidden());
        verifyNoInteractions(types, users, audits);
    }

    // Origin 누락·불허와 세션 만료를 쓰기 전에 차단한다.
    @Test
    void enforcesOriginAndAuthentication() throws Exception {
        mvc.perform(post(BASE).contentType(MediaType.APPLICATION_JSON).content(BODY)).andExpect(status().isForbidden());
        mvc.perform(put(BASE + "/1").header("Origin", "https://other.example")
                        .contentType(MediaType.APPLICATION_JSON).content(BODY.replace("{", "{\"version\":0,")))
                .andExpect(status().isForbidden());
        mvc.perform(delete(BASE + "/1").param("version", "0")).andExpect(status().isForbidden());
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get(BASE + "/management")).andExpect(status().isUnauthorized());
        mvc.perform(delete(BASE + "/1").param("version", "0").header("Origin", ORIGIN))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(types, users, audits);
    }

    // 실제 역할과 계정 상태를 인증 응답에 담는다.
    private AuthResponse user(UserRoleType role, UserStatus status) {
        return new AuthResponse(new AuthResponse.UserInfo("1", "admin@example.com", "관리자", status, null,
                List.of(), List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null))));
    }
}

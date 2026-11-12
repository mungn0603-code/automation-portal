package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpQaDetailResponse;
import com.team1.portal.domain.nlp.dto.NlpQaSaveRequest;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.repository.NlpQaRepository;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NlpQaServiceTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final NlpQaRepository repository = mock(NlpQaRepository.class);
    private final NlpKnowledgeStateRepository knowledge = mock(NlpKnowledgeStateRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final Instant now = Instant.parse("2026-11-12T00:00:00Z");
    private final NlpQaService service = new NlpQaService(
            repository, knowledge, audits, users, new ObjectMapper(),
            Clock.fixed(now, ZoneOffset.UTC), new NlpManagementValidator(businesses)
    );

    // 같은 판과 유효한 공개 사업·출처를 기본 등록 조건으로 구성한다.
    @BeforeEach
    void setUp() {
        when(knowledge.lockRevision()).thenReturn(4L);
        when(knowledge.advance(now)).thenReturn(5L);
        when(businesses.countByIdInAndActiveTrue(anyList()))
                .thenAnswer(invocation -> (long) ((List<?>) invocation.getArgument(0)).size());
        when(repository.sourceExists(9L)).thenReturn(true);
        when(repository.create(any(), anyList(), any(), eq(now))).thenReturn(7L);
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));
    }

    // 출처 없음·문서만·문서와 쪽수 및 전체/지정 사업을 저장하고 판·감사를 한 번씩 갱신한다.
    @ParameterizedTest
    @CsvSource({"ALL,,", "SELECTED,9,", "SELECTED,9,3"})
    void createsQaWithOptionalSourceAndAudit(String scope, String source, Integer page) {
        var request = request(scope, scope.equals("ALL") ? List.of() : List.of("3", "2"), source, page);
        var response = service.create(admin(), request);
        assertEquals("7", response.id());
        assertEquals(5L, response.revision());
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        var order = inOrder(knowledge, businesses, repository, audits);
        order.verify(knowledge).lockRevision();
        order.verify(repository).create(eq(request), eq(scope.equals("ALL") ? List.of() : List.of(2L, 3L)),
                eq(source == null ? null : Long.valueOf(source)), eq(now));
        order.verify(knowledge).advance(now);
        order.verify(audits).save(audit.capture());
        assertEquals("CREATE_NLP_QA", audit.getValue().getAction());
        assertEquals("NLP_QA", audit.getValue().getTargetType());
        assertEquals(7L, audit.getValue().getTargetId());
        assertNull(audit.getValue().getBeforeData());
        assertEquals(new ObjectMapper().writeValueAsString(request), audit.getValue().getAfterData());
        assertEquals(now, audit.getValue().getCreatedAt());
        if (source == null) {
            verify(repository, never()).sourceExists(anyLong());
        }
    }

    // 판 충돌·키 중복·무효 사업·출처 누락·쪽수 단독 지정·ID 범위를 저장 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"STALE,CONFLICT", "KEY,CONFLICT", "BUSINESS,VALIDATION_ERROR", "SOURCE,NOT_FOUND",
            "PAGE,VALIDATION_ERROR", "DUPLICATE,VALIDATION_ERROR", "ALL,VALIDATION_ERROR",
            "EMPTY,VALIDATION_ERROR", "OVERFLOW,VALIDATION_ERROR"})
    void rejectsInvalidCreate(String scenario, ErrorCode code) {
        switch (scenario) {
            case "STALE" -> when(knowledge.lockRevision()).thenReturn(5L);
            case "KEY" -> when(repository.keyExists("QA-NEW")).thenReturn(true);
            case "BUSINESS" -> when(businesses.countByIdInAndActiveTrue(anyList())).thenReturn(0L);
            case "SOURCE" -> when(repository.sourceExists(9L)).thenReturn(false);
        }
        var businesses = switch (scenario) {
            case "DUPLICATE" -> List.of("2", "2");
            case "EMPTY" -> List.<String>of();
            default -> List.of("2");
        };
        String source = scenario.equals("PAGE") ? null : scenario.equals("OVERFLOW") ? "9223372036854775808" : "9";
        var request = request(scenario.equals("ALL") ? "ALL" : "SELECTED", businesses, source, 3);
        var error = assertThrows(BusinessException.class, () -> service.create(admin(), request));
        assertEquals(code, error.getErrorCode());
        verify(repository, never()).create(any(), anyList(), any(), any());
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
        if (scenario.equals("STALE")) {
            verifyNoInteractions(repository);
        }
    }

    // 등록·수정 중 키 중복만 충돌로 변환하고 다른 무결성 오류와 판·감사 미실행을 보존한다.
    @ParameterizedTest
    @CsvSource({"CREATE,true", "CREATE,false", "UPDATE,true", "UPDATE,false"})
    void stopsBeforeRevisionOnPersistenceFailure(String operation, boolean duplicate) {
        var failure = duplicate
                ? new DuplicateKeyException("동시 키 중복")
                : new DataIntegrityViolationException("저장 실패");
        RuntimeException error;
        if ("CREATE".equals(operation)) {
            when(repository.create(any(), anyList(), any(), any())).thenThrow(failure);
            error = assertThrows(RuntimeException.class,
                    () -> service.create(admin(), request("ALL", List.of(), null, null)));
        } else {
            when(repository.findDetail(7L, 4L)).thenReturn(Optional.of(new NlpQaDetailResponse(
                    "7", 4L, "QA-OLD", "이전", "이전", "ALL", List.of(), null, null, true
            )));
            doThrow(failure).when(repository).update(anyLong(), any(), anyList(), any(), any());
            error = assertThrows(RuntimeException.class,
                    () -> service.update(admin(), "7", request("ALL", List.of(), null, null)));
        }
        if (duplicate) {
            assertEquals(ErrorCode.CONFLICT, assertInstanceOf(BusinessException.class, error).getErrorCode());
        } else {
            assertSame(failure, error);
        }
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
    }

    // 원문·사업·출처·활성 상태 변경을 한 판과 전후 감사로 저장한다.
    @ParameterizedTest
    @CsvSource({"ALL,,,false", "SELECTED,9,,true", "SELECTED,9,3,false"})
    void updatesQaAndActivationWithAudit(String scope, String source, Integer page, boolean active) {
        var before = new NlpQaDetailResponse(
                "7", 4L, "QA-NEW", "이전 질문", "이전 답변", "ALL", List.of(), "9", 1, !active
        );
        when(repository.findDetail(7L, 4L)).thenReturn(Optional.of(before));
        var request = new NlpQaSaveRequest(
                4L, "QA-NEW", "수정 질문\n원문", "수정 답변\n원문", scope,
                scope.equals("ALL") ? List.of() : List.of("3", "2"), source, page, active
        );
        var response = service.update(admin(), "7", request);
        assertEquals("7", response.id());
        assertEquals(5L, response.revision());
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        var ids = scope.equals("ALL") ? List.<Long>of() : List.of(2L, 3L);
        var order = inOrder(knowledge, businesses, repository, audits);
        order.verify(knowledge).lockRevision();
        order.verify(repository).findDetail(7L, 4L);
        order.verify(repository).keyExistsExcept("QA-NEW", 7L);
        order.verify(repository).update(7L, request, ids, source == null ? null : Long.valueOf(source), now);
        order.verify(knowledge).advance(now);
        order.verify(audits).save(audit.capture());
        assertEquals("UPDATE_NLP_QA", audit.getValue().getAction());
        assertEquals("NLP_QA", audit.getValue().getTargetType());
        assertEquals(7L, audit.getValue().getTargetId());
        assertEquals(new ObjectMapper().writeValueAsString(before), audit.getValue().getBeforeData());
        assertEquals(new ObjectMapper().writeValueAsString(new NlpQaDetailResponse(
                "7", 5L, request.qaKey(), request.question(), request.answer(), scope,
                ids.stream().map(String::valueOf).toList(), source, page, active
        )), audit.getValue().getAfterData());
        verify(repository, never()).create(any(), anyList(), any(), any());
    }

    // 활성·비활성 원본의 사업 순서만 다른 재전송은 판·시각·감사를 유지한다.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void preservesVersionWhenContentIsUnchanged(boolean active) {
        var before = new NlpQaDetailResponse(
                "7", 4L, "QA-NEW", "질문", "답변", "SELECTED", List.of("2", "3"), "9", 3, active
        );
        when(repository.findDetail(7L, 4L)).thenReturn(Optional.of(before));
        var response = service.update(admin(), "7", new NlpQaSaveRequest(
                4L, "QA-NEW", "질문", "답변", "SELECTED", List.of("3", "2"), "9", 3, active
        ));
        assertEquals(4L, response.revision());
        verify(repository, never()).update(anyLong(), any(), anyList(), any(), any());
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
    }

    // 비활성 사업·삭제된 출처를 유지한 비활성화·무변경 저장과 출처 쪽수 변경을 허용한다.
    @ParameterizedTest
    @CsvSource({"true,3", "false,3", "false,4"})
    void preservesUnavailableLinksWhenSaving(boolean active, int page) {
        when(repository.findDetail(7L, 4L)).thenReturn(Optional.of(new NlpQaDetailResponse(
                "7", 4L, "QA-NEW", "질문", "답변", "SELECTED", List.of("2"), "9", 3, true
        )));
        when(businesses.countByIdInAndActiveTrue(List.of(2L))).thenReturn(0L);
        when(repository.sourceExists(9L)).thenReturn(false);
        var request = new NlpQaSaveRequest(
                4L, "QA-NEW", "질문", "답변", "SELECTED", List.of("2"), "9", page, active
        );
        var response = service.update(admin(), "7", request);
        assertEquals(active ? 4L : 5L, response.revision());
        verifyNoInteractions(businesses);
        verify(repository, never()).sourceExists(anyLong());
        if (active) {
            verify(repository, never()).update(anyLong(), any(), anyList(), any(), any());
            verify(knowledge, never()).advance(any());
            verifyNoInteractions(audits);
        } else {
            verify(repository).update(7L, request, List.of(2L), 9L, now);
            verify(knowledge).advance(now);
            verify(audits).save(any());
        }
    }

    // 수정의 충돌·누락·연결 오류·ID 오류는 원본·판·감사를 변경하지 않는다.
    @ParameterizedTest
    @CsvSource({"STALE,CONFLICT", "MISSING,NOT_FOUND", "KEY,CONFLICT", "BUSINESS,VALIDATION_ERROR",
            "SOURCE,NOT_FOUND", "PAGE,VALIDATION_ERROR", "ID,VALIDATION_ERROR"})
    void rejectsInvalidUpdate(String scenario, ErrorCode code) {
        when(repository.findDetail(7L, 4L)).thenReturn(Optional.of(new NlpQaDetailResponse(
                "7", 4L, "QA-OLD", "이전", "이전", "ALL", List.of(), null, null, true
        )));
        switch (scenario) {
            case "STALE" -> when(knowledge.lockRevision()).thenReturn(5L);
            case "MISSING" -> when(repository.findDetail(7L, 4L)).thenReturn(Optional.empty());
            case "KEY" -> when(repository.keyExistsExcept("QA-NEW", 7L)).thenReturn(true);
            case "BUSINESS" -> when(businesses.countByIdInAndActiveTrue(anyList())).thenReturn(0L);
            case "SOURCE" -> when(repository.sourceExists(9L)).thenReturn(false);
        }
        var request = request("SELECTED", List.of("2"), scenario.equals("PAGE") ? null : "9", 3);
        var error = assertThrows(BusinessException.class,
                () -> service.update(admin(), scenario.equals("ID") ? "01" : "7", request));
        assertEquals(code, error.getErrorCode());
        verify(repository, never()).update(anyLong(), any(), anyList(), any(), any());
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
        if (scenario.equals("STALE") || scenario.equals("ID")) {
            verifyNoInteractions(repository);
        }
    }

    // 공개 범위와 선택 출처를 조합한 등록 원문을 만든다.
    private NlpQaSaveRequest request(
            String scope, // Q&A 공개 범위
            List<String> businesses, // 공개 사업 ID
            String source, // 출처 문서 ID
            Integer page // 출처 쪽수
    ) {
        return new NlpQaSaveRequest(
                4L, "QA-NEW", "질문\n원문", "답변\n원문", scope, businesses, source, page, false
        );
    }

    // 등록 권한을 가진 실제 관리자를 구성한다.
    private AuthResponse.UserInfo admin() {
        return new AuthResponse.UserInfo(
                "1", "test@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );
    }
}

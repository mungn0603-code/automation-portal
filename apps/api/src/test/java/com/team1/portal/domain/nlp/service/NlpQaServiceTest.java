package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpQaCreateRequest;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.repository.NlpQaRepository;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NlpQaServiceTest {
    private final NlpQaRepository repository = mock(NlpQaRepository.class);
    private final NlpKnowledgeStateRepository knowledge = mock(NlpKnowledgeStateRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final Instant now = Instant.parse("2026-11-12T00:00:00Z");
    private final NlpQaService service = new NlpQaService(
            repository, knowledge, audits, users, new ObjectMapper(), Clock.fixed(now, ZoneOffset.UTC)
    );

    // 같은 판과 유효한 공개 사업·출처를 기본 등록 조건으로 구성한다.
    @BeforeEach
    void setUp() {
        when(knowledge.lockRevision()).thenReturn(4L);
        when(knowledge.advance(now)).thenReturn(5L);
        when(repository.businessesExist(anyList())).thenReturn(true);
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
        var order = inOrder(knowledge, repository, audits);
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
            case "BUSINESS" -> when(repository.businessesExist(anyList())).thenReturn(false);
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

    // 원문 저장에 실패하면 판 증가·감사 단계로 진행하지 않는다.
    @Test
    void stopsBeforeRevisionOnPersistenceFailure() {
        when(repository.create(any(), anyList(), any(), any()))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("저장 실패"));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> service.create(admin(), request("ALL", List.of(), null, null)));
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
    }

    // 공개 범위와 선택 출처를 조합한 등록 원문을 만든다.
    private NlpQaCreateRequest request(
            String scope, // Q&A 공개 범위
            List<String> businesses, // 공개 사업 ID
            String source, // 출처 문서 ID
            Integer page // 출처 쪽수
    ) {
        return new NlpQaCreateRequest(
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

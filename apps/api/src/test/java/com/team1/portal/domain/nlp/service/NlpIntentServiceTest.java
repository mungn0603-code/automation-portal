package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentCreateRequest;
import com.team1.portal.domain.nlp.repository.NlpIntentRepository;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NlpIntentServiceTest {
    private final NlpIntentRepository repository = mock(NlpIntentRepository.class);
    private final NlpKnowledgeStateRepository knowledge = mock(NlpKnowledgeStateRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final Instant now = Instant.parse("2026-11-11T00:00:00Z");
    private final NlpIntentService service = new NlpIntentService(
            repository, knowledge, audits, users, new ObjectMapper(), Clock.fixed(now, ZoneOffset.UTC)
    );

    // 동일 판과 유효한 연결을 기본 조건으로 구성한다.
    @BeforeEach
    void setUp() {
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));
        when(knowledge.lockRevision()).thenReturn(1L);
        when(knowledge.advance(now)).thenReturn(2L);
        when(repository.businessesExist(anyList())).thenReturn(true);
        when(repository.targetExists(anyString(), anyLong())).thenReturn(true);
        when(repository.create(any(), anyList(), eq(now))).thenReturn(7L);
    }

    // 세 종류의 대상과 전체·지정 사업을 저장하고 판·감사를 순서대로 갱신한다.
    @ParameterizedTest
    @CsvSource({"QA,ALL", "DOC,SELECTED", "SCREEN,ALL"})
    void createsTargetsWithRevisionAndAudit(String type, String scope) {
        var request = request(type, scope, scope.equals("ALL") ? List.of() : List.of("2"), List.of());
        var response = service.create(user(UserRoleType.ADMIN), request);
        assertEquals("7", response.id());
        assertEquals(2L, response.revision());
        var order = inOrder(knowledge, repository, audits);
        order.verify(knowledge).lockRevision();
        order.verify(repository).businessesExist(anyList());
        if (!type.equals("SCREEN")) {
            order.verify(repository).targetExists(type, 3L);
        }
        order.verify(repository).keyExists("test");
        order.verify(repository).create(eq(request), anyList(), eq(now));
        order.verify(knowledge).advance(now);
        order.verify(audits).save(any());
    }

    // 오래된 판은 연결 검사나 저장 전에 거부한다.
    @Test
    void rejectsStaleRevision() {
        when(knowledge.lockRevision()).thenReturn(2L);
        assertCode(ErrorCode.CONFLICT, request("SCREEN", "ALL", List.of(), List.of()));
        verifyNoInteractions(repository, audits);
    }

    // 대상 누락과 키 중복은 저장·판 증가 없이 구분해 거부한다.
    @Test
    void rejectsMissingTargetAndDuplicateKey() {
        when(repository.targetExists("QA", 3L)).thenReturn(false);
        assertCode(ErrorCode.NOT_FOUND, request("QA", "ALL", List.of(), List.of()));
        when(repository.keyExists("test")).thenReturn(true);
        assertCode(ErrorCode.CONFLICT, request("SCREEN", "ALL", List.of(), List.of()));
        verify(repository, never()).create(any(), anyList(), any());
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
    }

    // 공개 범위·중복·유효하지 않은 사업은 필드 오류로 거부한다.
    @Test
    void rejectsInvalidBusinessAndExamples() {
        assertCode(ErrorCode.VALIDATION_ERROR, request("SCREEN", "ALL", List.of("2"), List.of()));
        assertCode(ErrorCode.VALIDATION_ERROR, request("SCREEN", "SELECTED", List.of(), List.of()));
        assertCode(ErrorCode.VALIDATION_ERROR, request("SCREEN", "SELECTED", List.of("2", "2"), List.of()));
        assertCode(ErrorCode.VALIDATION_ERROR, request("SCREEN", "ALL", List.of(), List.of("질문", "질문")));
        when(repository.businessesExist(List.of(2L))).thenReturn(false);
        assertCode(ErrorCode.VALIDATION_ERROR, request("SCREEN", "SELECTED", List.of("2"), List.of()));
        verify(repository, never()).create(any(), anyList(), any());
        verifyNoInteractions(audits);
    }

    // 외부 경로와 종류가 섞인 대상 입력을 거부한다.
    @ParameterizedTest
    @CsvSource({"//evil.com", "https://evil.com", "relative"})
    void rejectsUnsafePaths(String path) {
        assertCode(ErrorCode.VALIDATION_ERROR, new NlpIntentCreateRequest(
                1L, "test", "시험", "ALL", List.of(), "SCREEN", null, null, path, true, List.of()
        ));
    }

    // 종류별 필수 연결 누락과 다른 종류의 연결 혼용을 거부한다.
    @ParameterizedTest
    @CsvSource({"QA,,,", "DOC,,,", "QA,3,4,", "DOC,3,4,", "SCREEN,3,,/tasks"})
    void rejectsMixedOrMissingTargets(String type, String qa, String doc, String path) {
        assertCode(ErrorCode.VALIDATION_ERROR, new NlpIntentCreateRequest(
                1L, "test", "시험", "ALL", List.of(), type, qa, doc, path, true, List.of()
        ));
        verify(repository, never()).create(any(), anyList(), any());
        verifyNoInteractions(audits);
    }

    // 관리자 화면 열람 전용도 등록은 잠금 전에 거부한다.
    @Test
    void deniesViewer() {
        var exception = assertThrows(BusinessException.class,
                () -> service.create(user(UserRoleType.VIEWER), request("SCREEN", "ALL", List.of(), List.of())));
        assertEquals(ErrorCode.ACCESS_DENIED, exception.getErrorCode());
        verifyNoInteractions(knowledge, repository, audits);
    }

    // 실패 응답의 업무 오류 코드를 확인한다.
    private void assertCode(ErrorCode code, NlpIntentCreateRequest request) {
        var exception = assertThrows(BusinessException.class, () -> service.create(user(UserRoleType.ADMIN), request));
        assertEquals(code, exception.getErrorCode());
    }

    // 대상 종류별로 필요한 연결만 채운다.
    private NlpIntentCreateRequest request(String type, String scope, List<String> businesses, List<String> examples) {
        return new NlpIntentCreateRequest(
                1L, "test", "시험", scope, businesses, type,
                type.equals("QA") ? "3" : null, type.equals("DOC") ? "3" : null,
                type.equals("SCREEN") ? "/tasks" : null, true, examples
        );
    }

    // 실제 관리자와 열람 전용 사용자를 구분한다.
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo(
                "1", "test@example.com", "시험", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null))
        );
    }
}

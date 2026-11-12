package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentCreateRequest;
import com.team1.portal.domain.nlp.dto.NlpIntentExamplesResponse.Example;
import com.team1.portal.domain.nlp.dto.NlpIntentUpdateRequest;
import com.team1.portal.domain.nlp.repository.NlpIntentRepository.IntentState;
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
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NlpIntentServiceTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final NlpIntentRepository repository = mock(NlpIntentRepository.class);
    private final NlpKnowledgeStateRepository knowledge = mock(NlpKnowledgeStateRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final Instant now = Instant.parse("2026-11-11T00:00:00Z");
    private final NlpIntentService service = new NlpIntentService(
            repository, knowledge, audits, users, new ObjectMapper(),
            Clock.fixed(now, ZoneOffset.UTC), new NlpManagementValidator(businesses)
    );

    // 동일 판과 유효한 연결을 기본 조건으로 구성한다.
    @BeforeEach
    void setUp() {
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));
        when(knowledge.lockRevision()).thenReturn(1L);
        when(knowledge.advance(now)).thenReturn(2L);
        when(businesses.countByIdInAndActiveTrue(anyList()))
                .thenAnswer(invocation -> (long) ((List<?>) invocation.getArgument(0)).size());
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
        var order = inOrder(knowledge, businesses, repository, audits);
        order.verify(knowledge).lockRevision();
        if ("SELECTED".equals(scope)) {
            order.verify(businesses).countByIdInAndActiveTrue(List.of(2L));
        }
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

    // 등록·수정 중 키 중복만 충돌로 변환하고 다른 무결성 오류와 판·감사 미실행을 보존한다.
    @ParameterizedTest
    @CsvSource({"CREATE,true", "CREATE,false", "UPDATE,true", "UPDATE,false"})
    void handlesPersistenceConflict(String operation, boolean duplicate) {
        var failure = duplicate
                ? new DuplicateKeyException("동시 키 중복")
                : new DataIntegrityViolationException("저장 실패");
        RuntimeException error;
        if ("CREATE".equals(operation)) {
            when(repository.create(any(), anyList(), any())).thenThrow(failure);
            error = assertThrows(RuntimeException.class, () -> service.create(
                    user(UserRoleType.ADMIN), request("SCREEN", "ALL", List.of(), List.of())
            ));
        } else {
            when(repository.findState(7L)).thenReturn(Optional.of(
                    state("old", "ALL", List.of(), "SCREEN", null, null, "/tasks", true)
            ));
            doThrow(failure).when(repository).update(anyLong(), any(), any());
            error = assertThrows(RuntimeException.class, () -> service.update(
                    user(UserRoleType.ADMIN), "7", new NlpIntentUpdateRequest(
                            1L, "test", "시험", "ALL", List.of(), "SCREEN", null, null, "/tasks", true, List.of()
                    )
            ));
            verify(repository, never()).replaceExamples(anyLong(), anyList(), anyList(), any());
        }
        if (duplicate) {
            assertEquals(ErrorCode.CONFLICT, assertInstanceOf(BusinessException.class, error).getErrorCode());
        } else {
            assertSame(failure, error);
        }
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
        when(businesses.countByIdInAndActiveTrue(List.of(2L))).thenReturn(0L);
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

    // 대상 종류를 바꾸면서 의도 원본·판·전후 감사 정보를 함께 갱신한다.
    @ParameterizedTest
    @CsvSource({"QA,ALL", "DOC,SELECTED", "SCREEN,ALL"})
    void updatesIntentWithBeforeAndAfterAudit(String type, String scope) {
        var before = state("old", "ALL", List.of(), "SCREEN", null, null, "/old", true);
        when(repository.findState(7L)).thenReturn(Optional.of(before));
        var create = request(type, scope, scope.equals("ALL") ? List.of() : List.of("2"), List.of());
        var update = new NlpIntentUpdateRequest(
                1L, create.intentKey(), create.name(), create.businessScope(), create.businessIds(),
                create.targetType(), create.qaId(), create.documentId(), create.path(), false, List.of()
        );
        var response = service.update(user(UserRoleType.ADMIN), "7", update);
        assertEquals("7", response.id());
        assertEquals(2L, response.revision());
        var saved = ArgumentCaptor.forClass(IntentState.class);
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        var order = inOrder(knowledge, businesses, repository, audits);
        order.verify(knowledge).lockRevision();
        order.verify(repository).findState(7L);
        order.verify(repository).update(eq(7L), saved.capture(), eq(now));
        order.verify(knowledge).advance(now);
        order.verify(audits).save(audit.capture());
        assertEquals(type, saved.getValue().targetType());
        assertFalse(saved.getValue().active());
        assertEquals(new ObjectMapper().writeValueAsString(Map.of("intent", before, "examples", List.of())),
                audit.getValue().getBeforeData());
        assertEquals(new ObjectMapper().writeValueAsString(Map.of("intent", saved.getValue(), "examples", List.of())),
                audit.getValue().getAfterData());
        assertEquals("UPDATE_NLP_INTENT", audit.getValue().getAction());
        assertEquals(7L, audit.getValue().getTargetId());
        verify(repository, never()).create(any(), anyList(), any());
    }

    // 사업 순서만 달라진 재전송은 판·시각·감사를 변경하지 않는다.
    @Test
    void preservesRevisionWhenOnlyBusinessOrderChanges() {
        when(repository.findState(7L)).thenReturn(Optional.of(
                state("test", "SELECTED", List.of(2L, 3L), "SCREEN", null, null, "/tasks", true)
        ));
        var response = service.update(user(UserRoleType.ADMIN), "7", new NlpIntentUpdateRequest(
                1L, "test", "시험", "SELECTED", List.of("3", "2"), "SCREEN", null, null, "/tasks", true, List.of()
        ));
        assertEquals(1L, response.revision());
        verify(repository, never()).update(anyLong(), any(), any());
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
    }

    // 비활성 사업·삭제된 대상 연결을 유지해도 비활성화와 무변경 저장은 허용한다.
    @ParameterizedTest
    @CsvSource({"QA,true", "QA,false", "DOC,true", "DOC,false"})
    void preservesUnavailableLinksWhenSaving(String type, boolean active) {
        String qa = "QA".equals(type) ? "3" : null;
        String doc = "DOC".equals(type) ? "3" : null;
        when(repository.findState(7L)).thenReturn(Optional.of(
                state("test", "SELECTED", List.of(2L), type, qa, doc, null, true)
        ));
        when(businesses.countByIdInAndActiveTrue(List.of(2L))).thenReturn(0L);
        when(repository.targetExists(type, 3L)).thenReturn(false);
        var response = service.update(user(UserRoleType.ADMIN), "7", new NlpIntentUpdateRequest(
                1L, "test", "시험", "SELECTED", List.of("2"), type, qa, doc, null, active, List.of()
        ));
        assertEquals(active ? 1L : 2L, response.revision());
        verifyNoInteractions(businesses);
        verify(repository, never()).targetExists(anyString(), anyLong());
        if (active) {
            verify(repository, never()).update(anyLong(), any(), any());
            verify(knowledge, never()).advance(any());
            verifyNoInteractions(audits);
        } else {
            verify(repository).update(eq(7L), any(), eq(now));
            verify(knowledge).advance(now);
            verify(audits).save(any());
        }
    }

    // 수정의 충돌·누락·권한·연결 오류는 원본과 판·감사를 변경하지 않는다.
    @ParameterizedTest
    @CsvSource({
            "STALE,CONFLICT", "MISSING,NOT_FOUND", "KEY,CONFLICT", "VIEWER,ACCESS_DENIED",
            "BUSINESS,VALIDATION_ERROR", "TARGET,NOT_FOUND", "ID,VALIDATION_ERROR"
    })
    void rejectsInvalidUpdates(String scenario, ErrorCode code) {
        when(repository.findState(7L)).thenReturn(Optional.of(
                state("old", "ALL", List.of(), "SCREEN", null, null, "/old", true)
        ));
        switch (scenario) {
            case "STALE" -> when(knowledge.lockRevision()).thenReturn(2L);
            case "MISSING" -> when(repository.findState(7L)).thenReturn(Optional.empty());
            case "KEY" -> when(repository.keyExistsExcept("test", 7L)).thenReturn(true);
            case "BUSINESS" -> when(businesses.countByIdInAndActiveTrue(List.of(2L))).thenReturn(0L);
            case "TARGET" -> when(repository.targetExists("QA", 3L)).thenReturn(false);
        }
        var update = new NlpIntentUpdateRequest(
                1L, "test", "시험", "SELECTED", List.of("2"), "QA", "3", null, null, true, List.of()
        );
        var error = assertThrows(BusinessException.class, () -> service.update(
                user(scenario.equals("VIEWER") ? UserRoleType.VIEWER : UserRoleType.ADMIN),
                scenario.equals("ID") ? "01" : "7", update
        ));
        assertEquals(code, error.getErrorCode());
        verify(repository, never()).update(anyLong(), any(), any());
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
        if (scenario.equals("VIEWER") || scenario.equals("ID")) {
            verifyNoInteractions(knowledge);
        }
    }

    // 의도는 같아도 예시 추가·수정·제거를 한 판과 전후 감사에 반영한다.
    @Test
    void savesExamplesAndIntentInOneRevision() {
        var before = state("test", "ALL", List.of(), "SCREEN", null, null, "/tasks", true);
        var beforeExamples = List.of(new Example("10", "유지"), new Example("11", "이전"), new Example("12", "삭제"));
        var afterExamples = List.of(new Example("10", "유지"), new Example("11", "수정"), new Example("13", "추가"));
        var requested = List.of(
                new NlpIntentUpdateRequest.Example("10", "유지"),
                new NlpIntentUpdateRequest.Example("11", "수정"),
                new NlpIntentUpdateRequest.Example(null, "추가")
        );
        when(repository.findState(7L)).thenReturn(Optional.of(before));
        when(repository.findAllExamples(7L)).thenReturn(beforeExamples);
        when(repository.replaceExamples(7L, beforeExamples, requested, now)).thenReturn(afterExamples);
        var response = service.update(user(UserRoleType.ADMIN), "7", updateRequest(requested));
        assertEquals(2L, response.revision());
        assertEquals(afterExamples, response.examples());
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        var order = inOrder(repository, knowledge, audits);
        order.verify(repository).update(7L, before, now);
        order.verify(repository).replaceExamples(7L, beforeExamples, requested, now);
        order.verify(knowledge).advance(now);
        order.verify(audits).save(audit.capture());
        assertEquals(new ObjectMapper().writeValueAsString(Map.of("intent", before, "examples", beforeExamples)),
                audit.getValue().getBeforeData());
        assertEquals(new ObjectMapper().writeValueAsString(Map.of("intent", before, "examples", afterExamples)),
                audit.getValue().getAfterData());
    }

    // 예시 순서만 바꾼 요청은 기존 ID·원문과 판을 유지한다.
    @Test
    void ignoresExampleOrderWithoutSaving() {
        when(repository.findState(7L)).thenReturn(Optional.of(
                state("test", "ALL", List.of(), "SCREEN", null, null, "/tasks", true)
        ));
        var before = List.of(new Example("2", "둘"), new Example("10", "열"));
        when(repository.findAllExamples(7L)).thenReturn(before);
        var response = service.update(user(UserRoleType.ADMIN), "7", updateRequest(List.of(
                new NlpIntentUpdateRequest.Example("10", "열"), new NlpIntentUpdateRequest.Example("2", "둘")
        )));
        assertEquals(1L, response.revision());
        assertEquals(before, response.examples());
        verify(repository, never()).update(anyLong(), any(), any());
        verify(repository, never()).replaceExamples(anyLong(), anyList(), anyList(), any());
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
    }

    // 다른 의도 ID·중복 ID/원문·잘못된 ID와 마지막 예시 제거는 저장 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"FOREIGN,VALIDATION_ERROR", "DUPLICATE_ID,VALIDATION_ERROR", "DUPLICATE_TEXT,VALIDATION_ERROR",
            "OVERFLOW,VALIDATION_ERROR", "LAST,CONFLICT"})
    void rejectsInvalidExampleEdits(String scenario, ErrorCode code) {
        when(repository.findState(7L)).thenReturn(Optional.of(
                state("test", "ALL", List.of(), "SCREEN", null, null, "/tasks", true)
        ));
        when(repository.findAllExamples(7L)).thenReturn(List.of(new Example("10", "이전")));
        var requested = switch (scenario) {
            case "FOREIGN" -> List.of(new NlpIntentUpdateRequest.Example("99", "다른 의도"));
            case "DUPLICATE_ID" -> List.of(new NlpIntentUpdateRequest.Example("10", "하나"),
                    new NlpIntentUpdateRequest.Example("10", "둘"));
            case "DUPLICATE_TEXT" -> List.of(new NlpIntentUpdateRequest.Example("10", "동일"),
                    new NlpIntentUpdateRequest.Example(null, "동일"));
            case "OVERFLOW" -> List.of(new NlpIntentUpdateRequest.Example("9223372036854775808", "범위 초과"));
            default -> List.<NlpIntentUpdateRequest.Example>of();
        };
        var error = assertThrows(BusinessException.class,
                () -> service.update(user(UserRoleType.ADMIN), "7", updateRequest(requested)));
        assertEquals(code, error.getErrorCode());
        verify(repository, never()).update(anyLong(), any(), any());
        verify(repository, never()).replaceExamples(anyLong(), anyList(), anyList(), any());
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
    }

    // 다른 활성 의도에 예시가 남아 있으면 현재 의도의 예시를 모두 제거할 수 있다.
    @Test
    void allowsEmptyExamplesWhenOthersRemain() {
        when(repository.findState(7L)).thenReturn(Optional.of(
                state("test", "ALL", List.of(), "SCREEN", null, null, "/tasks", true)
        ));
        var before = List.of(new Example("10", "제거"));
        when(repository.findAllExamples(7L)).thenReturn(before);
        when(repository.hasExamplesOutside(7L)).thenReturn(true);
        when(repository.replaceExamples(7L, before, List.of(), now)).thenReturn(List.of());
        var response = service.update(user(UserRoleType.ADMIN), "7", updateRequest(List.of()));
        assertTrue(response.examples().isEmpty());
        assertEquals(2L, response.revision());
    }

    // 예시 저장 중 실패하면 판 증가·감사 단계로 진행하지 않는다.
    @Test
    void stopsBeforeRevisionWhenExamplePersistenceFails() {
        when(repository.findState(7L)).thenReturn(Optional.of(
                state("test", "ALL", List.of(), "SCREEN", null, null, "/tasks", true)
        ));
        when(repository.replaceExamples(eq(7L), anyList(), anyList(), eq(now)))
                .thenThrow(new DataIntegrityViolationException("저장 실패"));
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> service.update(user(UserRoleType.ADMIN), "7", updateRequest(List.of(
                        new NlpIntentUpdateRequest.Example(null, "신규")
                ))));
        verify(knowledge, never()).advance(any());
        verifyNoInteractions(audits);
    }

    // 의도 정보는 유지하고 전체 예시를 교체하는 요청을 만든다.
    private NlpIntentUpdateRequest updateRequest(List<NlpIntentUpdateRequest.Example> examples) {
        return new NlpIntentUpdateRequest(
                1L, "test", "시험", "ALL", List.of(), "SCREEN", null, null, "/tasks", true, examples
        );
    }

    // 비교·감사용 원본 상태를 구성한다.
    private IntentState state(
            String key, // 의도 키
            String scope, // 공개 범위
            List<Long> businesses, // 공개 사업 ID
            String type, // 답변 대상 종류
            String qa, // QA 연결 ID
            String doc, // 문서 연결 ID
            String path, // 내부 화면 경로
            boolean active // 활성 상태
    ) {
        return new IntentState(key, "시험", scope, businesses, type, qa, doc, path, active);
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

package com.team1.portal.domain.document.controller;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.document.dto.DocumentResponse;
import com.team1.portal.domain.document.repository.DocumentRepository;
import com.team1.portal.domain.document.service.DocumentService;
import com.team1.portal.domain.document.storage.DocumentFileStorage;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.service.NlpManagementValidator;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DocumentControllerTest {
    private final DocumentRepository repository = mock(DocumentRepository.class);
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final NlpKnowledgeStateRepository knowledge = mock(NlpKnowledgeStateRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final Connection connection = mock(Connection.class);
    @TempDir
    private Path directory;
    private MockMvc mvc;

    // 실제 파일 저장·트랜잭션 생명주기·서비스·HTTP 변환을 연결하고 DB 호출만 대체한다.
    @BeforeEach
    void setUp() throws Exception {
        var dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenReturn(connection);
        var target = new DocumentService(
                repository, new DocumentFileStorage(directory, DataSize.ofMegabytes(10)), businesses,
                new NlpManagementValidator(businesses),
                knowledge, audits, users, new ObjectMapper(), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),
                mock(org.springframework.context.ApplicationEventPublisher.class)
        );
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(new DataSourceTransactionManager(dataSource));
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(interceptor);
        mvc = MockMvcBuilders.standaloneSetup(new DocumentController((DocumentService) proxy.getProxy()))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN)));
        when(repository.activeTypeExists(1)).thenReturn(true);
        when(businesses.countByIdInAndActiveTrue(List.of(2L))).thenReturn(1L);
        when(repository.create(any(), any(), anyList(), eq(1L), any())).thenReturn(7L);
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));
    }

    // multipart 메타데이터·PDF·감사를 저장하며 지식 판 잠금·증가 없이 파일을 보존한다.
    @Test
    void registersPdfMetadataAndKeepsCommittedFile() throws Exception {
        mvc.perform(multipart("/api/admin/documents").file(metadata("SELECTED", "[\"2\"]"))
                        .file(pdf()).header("Origin", "http://localhost:5173"))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("7"))
                .andExpect(jsonPath("$.indexStatus").value("PENDING"));
        var stored = ArgumentCaptor.forClass(DocumentFileStorage.StoredFile.class);
        verify(repository).create(any(), stored.capture(), eq(List.of(2L)), eq(1L), eq(Instant.EPOCH));
        assertArrayEquals(pdf().getBytes(), Files.readAllBytes(directory.resolve(stored.getValue().key())));
        verifyNoInteractions(knowledge);
        verify(audits).save(argThat(log -> log.getAction().equals("CREATE_DOCUMENT") && log.getTargetId() == 7L));
        verify(connection).commit();
        verify(connection, never()).rollback();
    }

    // DB 중복 제약·감사 저장 실패 모두 롤백되며 이미 생성한 PDF도 함께 정리한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void cleansFileWhenDatabaseTransactionRollsBack(boolean auditFailure) throws Exception {
        if (auditFailure) {
            doThrow(new IllegalStateException("sensitive-db-detail")).when(audits).save(any());
        } else {
            when(repository.create(any(), any(), anyList(), anyLong(), any()))
                    .thenThrow(new DuplicateKeyException("sensitive-db-detail"));
        }
        mvc.perform(multipart("/api/admin/documents").file(metadata("ALL", "[]"))
                        .file(pdf()).header("Origin", "http://localhost:5173"))
                .andExpect(status().is(auditFailure ? 500 : 409))
                .andExpect(jsonPath("$.code").value(auditFailure ? "INTERNAL_ERROR" : "CONFLICT"));
        assertEquals(0, fileCount());
        verify(connection).rollback();
        verify(connection, never()).commit();
    }

    // 실제 관리자 외에는 파일 저장·메타데이터 조회 전에 거부한다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"ASSIGNEE", "LEADER", "VIEWER"})
    void deniesNonAdminBeforeSavingFile(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(role)));
        mvc.perform(multipart("/api/admin/documents").file(metadata("ALL", "[]"))
                        .file(pdf()).header("Origin", "http://localhost:5173"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(get("/api/admin/document-types")).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/documents")).andExpect(status().isForbidden());
        mvc.perform(delete("/api/admin/documents/7").param("contentRevision", "1")
                .header("Origin", "http://localhost:5173")).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/documents/7/retry-index").header("Origin", "http://localhost:5173"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(repository, knowledge, businesses, audits);
        assertEquals(0, fileCount());
    }

    // 공개 범위와 사업 목록의 조합·중복·없는 사업을 파일 생성 전에 거부한다.
    @ParameterizedTest
    @CsvSource(value = {"SELECTED|[]", "SELECTED|[\"2\",\"2\"]", "SELECTED|[\"3\"]",
            "SELECTED|[\"9223372036854775808\"]", "ALL|[\"2\"]"}, delimiter = '|')
    void rejectsInvalidBusinessScope(String scope, String ids) throws Exception {
        mvc.perform(multipart("/api/admin/documents").file(metadata(scope, ids))
                        .file(pdf()).header("Origin", "http://localhost:5173"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value("businessIds"));
        verify(repository, never()).create(any(), any(), anyList(), anyLong(), any());
        assertEquals(0, fileCount());
    }

    // JSON 메타데이터 검증 실패는 서비스·파일 저장 전에 차단한다.
    @ParameterizedTest
    @ValueSource(strings = {"{\"title\":\"\",\"documentTypeId\":\"1\",\"businessScope\":\"ALL\",\"businessIds\":[]}",
            "{\"title\":\"안내서\",\"documentTypeId\":\"0\",\"businessScope\":\"ALL\",\"businessIds\":[]}",
            "{\"title\":\"안내서\",\"documentTypeId\":\"1\",\"businessScope\":\"OTHER\",\"businessIds\":[]}",
            "{\"title\":\"안내서\",\"documentTypeId\":\"1\",\"businessScope\":\"ALL\",\"businessIds\":null}"})
    void rejectsInvalidMetadataBeforeService(String json) throws Exception {
        var metadata = new MockMultipartFile("metadata", "", "application/json",
                json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        mvc.perform(multipart("/api/admin/documents").file(metadata).file(pdf())
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(repository, knowledge, businesses, audits);
        assertEquals(0, fileCount());
    }

    // 비활성 문서 종류·제목 중복을 구분하며 실패 시 파일을 생성하지 않는다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsInactiveTypeOrExistingTitle(boolean duplicate) throws Exception {
        when(repository.activeTypeExists(1)).thenReturn(duplicate);
        when(repository.titleExists("안내서")).thenReturn(duplicate);
        mvc.perform(multipart("/api/admin/documents").file(metadata("ALL", "[]"))
                        .file(pdf()).header("Origin", "http://localhost:5173"))
                .andExpect(status().is(duplicate ? 409 : 404));
        assertEquals(0, fileCount());
        verify(repository, never()).create(any(), any(), anyList(), anyLong(), any());
    }

    // 활성 사용자는 역할과 무관하게 공개 문서를 조회하고 PDF 부분 범위로 열람한다.
    @ParameterizedTest
    @EnumSource(UserRoleType.class)
    void readsVisibleDocumentAndPdfRange(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(role)));
        var business = mock(com.team1.portal.domain.business.entity.Business.class);
        when(business.isActive()).thenReturn(true);
        when(businesses.findById(2L)).thenReturn(Optional.of(business));
        var stored = new DocumentFileStorage(directory, DataSize.ofMegabytes(10)).store(pdf());
        var row = new DocumentRepository.Row(7, stored.key(), document());
        when(repository.find(7, 2L, false)).thenReturn(Optional.of(row));
        when(repository.count(2L, false)).thenReturn(1L);
        when(repository.list(2L, false, 20, 0)).thenReturn(List.of(row));
        mvc.perform(get("/api/documents").param("businessId", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value("7"))
                .andExpect(jsonPath("$.items[0].pageCount").value(3))
                .andExpect(jsonPath("$.items[0].fileSizeBytes").value(12))
                .andExpect(jsonPath("$.items[0].updatedAt").value("1970-01-01T00:00:00Z"))
                .andExpect(jsonPath("$.items[0].createdBy.id").value("1"))
                .andExpect(jsonPath("$.items[0].createdBy.name").value("등록자"))
                .andExpect(jsonPath("$.items[0].storageKey").doesNotExist())
                .andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/documents/7/file").param("businessId", "2").header("Range", "bytes=0-4"))
                .andExpect(status().isPartialContent()).andExpect(content().string("%PDF-"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
    }

    // 다른 사업·삭제 문서의 파일은 조회 결과를 노출하지 않고 404로 거부한다.
    @Test
    void deniesDocumentOutsideSelectedBusiness() throws Exception {
        var business = mock(com.team1.portal.domain.business.entity.Business.class);
        when(business.isActive()).thenReturn(true);
        when(businesses.findById(2L)).thenReturn(Optional.of(business));
        when(repository.find(7, 2L, false)).thenReturn(Optional.empty());
        mvc.perform(get("/api/documents/7/file").param("businessId", "2"))
                .andExpect(status().isNotFound());
    }

    // 삭제는 현재 내용 판으로만 예약하며 오래된 판은 메타데이터·감사를 변경하지 않는다.
    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void deletesOnlyCurrentContentRevision(int revision) throws Exception {
        when(repository.find(7, null, true)).thenReturn(Optional.of(new DocumentRepository.Row(7, "key", document())));
        mvc.perform(delete("/api/admin/documents/7").param("contentRevision", Integer.toString(revision))
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().is(revision == 1 ? 202 : 409));
        if (revision == 1) {
            verify(repository).markDeleted(7, Instant.EPOCH);
            verify(knowledge).advance(Instant.EPOCH);
            verify(audits).save(argThat(value -> "DELETE_DOCUMENT".equals(value.getAction())));
        } else {
            verify(repository, never()).markDeleted(anyLong(), any());
            verifyNoInteractions(audits);
        }
    }

    // 재시도는 내용 판·지식 판을 올리지 않고 새 색인 예약만 남긴다.
    @Test
    void retriesIndexWithoutChangingContent() throws Exception {
        when(repository.find(7, null, true)).thenReturn(Optional.of(new DocumentRepository.Row(7, "key", document())));
        mvc.perform(post("/api/admin/documents/7/retry-index").header("Origin", "http://localhost:5173"))
                .andExpect(status().isAccepted());
        verify(repository).retry(7, Instant.EPOCH);
        verify(knowledge, never()).advance(any());
    }

    // 조회·처리 테스트에서 공통으로 사용할 경로 없는 메타데이터를 만든다.
    private DocumentResponse document() {
        return new DocumentResponse("7", "안내서", 3, 12L, Instant.EPOCH,
                new DocumentResponse.Author("1", "등록자"), "1", "안내", null, "FILE", "manual.pdf", null,
                "SELECTED", List.of("2"), 1, "READY", null, null, false);
    }

    // 문서 메타데이터 JSON 파트를 만든다.
    private MockMultipartFile metadata(String scope, String ids) {
        String json = "{\"title\":\"안내서\",\"documentTypeId\":\"1\",\"businessScope\":\"" + scope
                + "\",\"businessIds\":" + ids + ",\"effectiveDate\":\"2026-11-13\"}";
        return new MockMultipartFile("metadata", "", "application/json",
                json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    // 파일 형식 검사를 통과할 대표 PDF 헤더를 준비한다.
    private MockMultipartFile pdf() {
        return new MockMultipartFile("file", "manual.pdf", "application/pdf", "%PDF-1.7\nexample".getBytes());
    }

    // 관리자 열람 전용도 실제 관리자 역할과 구분되는 인증 정보를 만든다.
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo("1", "test@example.com", "시험", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null)));
    }

    // 모든 실패 경로에서 부분 파일이 남지 않았는지 확인한다.
    private long fileCount() throws Exception {
        try (var paths = Files.list(directory)) {
            return paths.count();
        }
    }
}

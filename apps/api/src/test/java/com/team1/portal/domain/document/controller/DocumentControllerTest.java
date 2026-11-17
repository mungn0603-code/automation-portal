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
import org.junit.jupiter.params.provider.NullSource;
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
    private final org.springframework.context.ApplicationEventPublisher events =
            mock(org.springframework.context.ApplicationEventPublisher.class);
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
                events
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
        mvc.perform(post("/api/admin/documents/links").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(linkJson("ALL", "[]", "https://example.com/manual")))
                .andExpect(status().isForbidden());
        mvc.perform(multipart("/api/admin/documents/7/file").file(replacementMetadata(1)).file(pdf())
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/documents/7/versions/1/restore").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"contentRevision\":2}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/documents/7/deletion-context")).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/documents/7/versions")).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/documents/7/versions/1/file")).andExpect(status().isForbidden());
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
        mvc.perform(post("/api/admin/documents/links").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(linkJson(scope, ids, "https://example.com/manual")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value("businessIds"));
        verify(repository, never()).createLink(any(), any(), anyList(), anyLong(), any());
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
        mvc.perform(post("/api/admin/documents/links").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content(json.substring(0, json.length() - 1) + ",\"externalUrl\":\"https://example.com/manual\"}"))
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
        mvc.perform(post("/api/admin/documents/links").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(linkJson("ALL", "[]", "https://example.com/manual")))
                .andExpect(status().is(duplicate ? 409 : 404));
        assertEquals(0, fileCount());
        verify(repository, never()).create(any(), any(), anyList(), anyLong(), any());
        verify(repository, never()).createLink(any(), any(), anyList(), anyLong(), any());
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

    // PDF만 요청한 클라이언트에도 LINK 파일 열람 거부를 빈 500 대신 JSON 409로 전달한다.
    @ParameterizedTest
    @CsvSource({"true,application/pdf", "false,application/pdf", "true,application/json", "false,application/json"})
    void rejectsLinkFileWithJsonConflictRegardlessOfAcceptedMedia(boolean admin, String accepted) throws Exception {
        var business = mock(com.team1.portal.domain.business.entity.Business.class);
        when(business.isActive()).thenReturn(true);
        when(businesses.findById(2L)).thenReturn(Optional.of(business));
        when(repository.find(7, admin ? null : 2L, false))
                .thenReturn(Optional.of(new DocumentRepository.Row(7, null, document("LINK", 1, null))));
        String path = admin ? "/api/admin/documents/7/file" : "/api/documents/7/file";
        mvc.perform(get(path).param("businessId", "2").accept(accepted))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(jsonPath("$.code").value("CONFLICT"));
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

    // 삭제 확인은 현재 판·전체 Q&A 참조 수만 읽고 문서나 지식 상태를 변경하지 않는다.
    @ParameterizedTest
    @ValueSource(longs = {0, 3})
    void readsDeletionContextWithoutChangingDocument(long count) throws Exception {
        when(repository.find(7, null, false)).thenReturn(Optional.of(new DocumentRepository.Row(7, "key", document())));
        when(repository.referencingQaCount(7)).thenReturn(count);
        mvc.perform(get("/api/admin/documents/7/deletion-context"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("7"))
                .andExpect(jsonPath("$.title").value("안내서"))
                .andExpect(jsonPath("$.contentRevision").value(1))
                .andExpect(jsonPath("$.referencingQaCount").value(count))
                .andExpect(jsonPath("$.storageKey").doesNotExist());
        verify(repository, never()).markDeleted(anyLong(), any());
        verifyNoInteractions(knowledge, audits, events);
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

    // 링크의 전체·지정 사업 공개와 감사 저장을 확인하고 파일·색인 작업은 만들지 않는다.
    @ParameterizedTest
    @CsvSource(value = {"ALL|[]|http://example.com/manual?q=1#part",
            "SELECTED|[\"2\"]|HTTPS://example.com/manual?q=1#part"}, delimiter = '|')
    void registersExternalLinkWithoutCreatingFileOrIndex(String scope, String ids, String url) throws Exception {
        when(repository.createLink(any(), any(), anyList(), eq(1L), any())).thenReturn(8L);
        mvc.perform(post("/api/admin/documents/links").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(linkJson(scope, ids, url)))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("8"))
                .andExpect(jsonPath("$.indexStatus").value("READY"));
        verify(repository).createLink(argThat(value -> value.businessScope().equals(scope)
                        && value.title().equals("안내서")), eq(url.replace("HTTPS:", "https:")),
                eq(scope.equals("ALL") ? List.of() : List.of(2L)), eq(1L), eq(Instant.EPOCH));
        verify(audits).save(argThat(log -> log.getAction().equals("CREATE_DOCUMENT") && log.getTargetId() == 8L));
        verifyNoInteractions(knowledge, events);
        assertEquals(0, fileCount());
        verify(connection).commit();
    }

    // 스크립트·상대 주소·인증 정보·잘못된 호스트와 포트는 링크 저장 전에 거부한다.
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "javascript:alert(1)", "/manual", "//example.com/manual", "ftp://example.com/a",
            "https://user:password@example.com/a", "https:///manual", "https://example.com:99999/a", "https://exa mple.com"})
    void rejectsInvalidExternalUrl(String url) throws Exception {
        mvc.perform(post("/api/admin/documents/links").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(linkJson("ALL", "[]", url)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("externalUrl"));
        verify(repository, never()).createLink(any(), any(), anyList(), anyLong(), any());
        verifyNoInteractions(audits, events);
        assertEquals(0, fileCount());
    }

    // 외부 주소 2048자는 허용하고 2049자는 저장 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"2048,201", "2049,400"})
    void validatesExternalUrlLengthBoundary(int length, int expected) throws Exception {
        String prefix = "https://example.com/";
        String url = prefix + "a".repeat(length - prefix.length());
        when(repository.createLink(any(), any(), anyList(), anyLong(), any())).thenReturn(8L);
        mvc.perform(post("/api/admin/documents/links").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(linkJson("ALL", "[]", url)))
                .andExpect(status().is(expected));
        if (expected == 201) {
            verify(repository).createLink(any(), eq(url), eq(List.of()), eq(1L), eq(Instant.EPOCH));
        } else {
            verifyNoInteractions(repository, audits, events);
        }
    }

    // 링크 중복 경합·감사 저장 실패는 등록 트랜잭션을 롤백한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rollsBackLinkOnDuplicateRaceOrAuditFailure(boolean auditFailure) throws Exception {
        if (auditFailure) {
            when(repository.createLink(any(), any(), anyList(), anyLong(), any())).thenReturn(8L);
            doThrow(new IllegalStateException("sensitive-db-detail")).when(audits).save(any());
        } else {
            when(repository.createLink(any(), any(), anyList(), anyLong(), any()))
                    .thenThrow(new DuplicateKeyException("sensitive-db-detail"));
        }
        mvc.perform(post("/api/admin/documents/links").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(linkJson("ALL", "[]", "https://example.com/manual")))
                .andExpect(status().is(auditFailure ? 500 : 409));
        verify(connection).rollback();
        verify(connection, never()).commit();
        verifyNoInteractions(events);
        assertEquals(0, fileCount());
    }

    // 공통 메타데이터에 JSON 이스케이프된 외부 주소를 붙인다.
    private String linkJson(String scope, String ids, String url) throws Exception {
        String json = new String(metadata(scope, ids).getBytes(), java.nio.charset.StandardCharsets.UTF_8);
        return json.substring(0, json.length() - 1) + ",\"externalUrl\":" + new ObjectMapper().writeValueAsString(url) + "}";
    }

    // 교체는 문서 ID를 유지하고 양쪽 판 보존·지식 갱신·재색인을 한 트랜잭션에 기록한다.
    @Test
    void replacesPdfAndPreservesPreviousFile() throws Exception {
        var old = new DocumentFileStorage(directory, DataSize.ofMegabytes(10)).store(pdf());
        when(repository.find(7, null, true)).thenReturn(Optional.of(new DocumentRepository.Row(7, old.key(), document())));
        mvc.perform(multipart("/api/admin/documents/7/file").file(replacementMetadata(1)).file(pdf())
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("7"))
                .andExpect(jsonPath("$.contentRevision").value(2))
                .andExpect(jsonPath("$.indexStatus").value("PENDING"));
        var capture = ArgumentCaptor.forClass(DocumentFileStorage.StoredFile.class);
        var order = inOrder(knowledge, repository, audits, events);
        order.verify(knowledge).lockRevision();
        order.verify(repository).find(7, null, true);
        order.verify(repository).snapshotVersion(7, 1, Instant.EPOCH);
        order.verify(repository).replaceFile(eq(7L), capture.capture(), eq(Instant.EPOCH));
        order.verify(repository).snapshotVersion(7, 1, Instant.EPOCH);
        order.verify(knowledge).advance(Instant.EPOCH);
        order.verify(audits).save(argThat(log -> log.getAction().equals("REPLACE_DOCUMENT_FILE")));
        order.verify(events).publishEvent(any(com.team1.portal.domain.document.event.DocumentIndexRequested.class));
        assertNotEquals(old.key(), capture.getValue().key());
        assertEquals(2, fileCount());
        verify(connection).commit();
    }

    // 교체 실패 시 기존 원본을 유지하고 생성한 새 파일만 롤백 정리한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preservesOriginalOnStaleRevisionOrAuditFailure(boolean auditFailure) throws Exception {
        var old = new DocumentFileStorage(directory, DataSize.ofMegabytes(10)).store(pdf());
        when(repository.find(7, null, true)).thenReturn(Optional.of(new DocumentRepository.Row(7, old.key(), document())));
        if (auditFailure) {
            doThrow(new IllegalStateException("audit failed")).when(audits).save(any());
        }
        mvc.perform(multipart("/api/admin/documents/7/file").file(replacementMetadata(auditFailure ? 1 : 2)).file(pdf())
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().is(auditFailure ? 500 : 409));
        assertEquals(1, fileCount());
        assertArrayEquals(pdf().getBytes(), Files.readAllBytes(directory.resolve(old.key())));
        verify(connection).rollback();
        verifyNoInteractions(events);
        if (!auditFailure) {
            verify(repository, never()).replaceFile(anyLong(), any(), any());
        }
    }

    // 삭제·미존재·LINK·판 상한·잘못된 입력은 교체 파일을 만들기 전에 차단한다.
    @ParameterizedTest
    @CsvSource({"missing,404", "deleted,404", "LINK,409", "overflow,409", "invalid,400"})
    void rejectsUnsupportedReplacementTargets(String mode, int expected) throws Exception {
        int revision = mode.equals("overflow") ? Integer.MAX_VALUE : 1;
        if (!mode.equals("missing")) {
            var info = document(mode.equals("LINK") ? "LINK" : "FILE", revision,
                    mode.equals("deleted") ? Instant.EPOCH : null);
            when(repository.find(7, null, true)).thenReturn(Optional.of(new DocumentRepository.Row(7, "key", info)));
        }
        mvc.perform(multipart("/api/admin/documents/7/file")
                        .file(replacementMetadata(mode.equals("invalid") ? 0 : revision)).file(pdf())
                        .header("Origin", "http://localhost:5173"))
                .andExpect(status().is(expected));
        mvc.perform(post("/api/admin/documents/7/versions/1/restore").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("{\"contentRevision\":" + (mode.equals("invalid") ? 0 : revision) + "}"))
                .andExpect(status().is(expected));
        assertEquals(0, fileCount());
        verify(repository, never()).replaceFile(anyLong(), any(), any());
        verify(repository, never()).restoreVersion(anyLong(), anyInt(), any());
        verifyNoInteractions(audits, events);
    }

    // 과거 판 목록·PDF 부분 열람도 현재 사업 공개 범위와 계정 권한을 따른다.
    @ParameterizedTest
    @EnumSource(UserRoleType.class)
    void readsVersionsAndOldPdfWithCurrentAccess(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(role)));
        var business = mock(com.team1.portal.domain.business.entity.Business.class);
        when(business.isActive()).thenReturn(true);
        when(businesses.findById(2L)).thenReturn(Optional.of(business));
        var stored = new DocumentFileStorage(directory, DataSize.ofMegabytes(10)).store(pdf());
        when(repository.find(7, 2L, false)).thenReturn(Optional.of(new DocumentRepository.Row(7, stored.key(), document())));
        var version = new DocumentResponse.Version(1, "FILE", "old.pdf", null, null, 17L, 3,
                new DocumentResponse.Author("1", "등록자"), Instant.EPOCH, false);
        var row = new DocumentRepository.VersionRow(stored.key(), version);
        when(repository.versionCount(7)).thenReturn(1L);
        when(repository.versions(7, 20, 0)).thenReturn(List.of(row));
        when(repository.version(7, 1)).thenReturn(Optional.of(row));
        mvc.perform(get("/api/documents/7/versions").param("businessId", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].contentRevision").value(1))
                .andExpect(jsonPath("$.items[0].current").value(false))
                .andExpect(jsonPath("$.items[0].createdBy.name").value("등록자"))
                .andExpect(jsonPath("$.items[0].storageKey").doesNotExist())
                .andExpect(jsonPath("$.totalElements").value(1));
        mvc.perform(get("/api/documents/7/versions/1/file").param("businessId", "2").header("Range", "bytes=0-4"))
                .andExpect(status().isPartialContent()).andExpect(content().string("%PDF-"));
        if (role == UserRoleType.ADMIN) {
            when(repository.find(7, null, false)).thenReturn(Optional.of(new DocumentRepository.Row(7, stored.key(), document())));
            mvc.perform(get("/api/admin/documents/7/versions")).andExpect(status().isOk());
            mvc.perform(get("/api/admin/documents/7/versions/1/file"))
                    .andExpect(status().isOk()).andExpect(content().bytes(pdf().getBytes()));
        }
    }

    // 다른 사업·삭제 문서는 과거 판이나 내부 저장 키의 존재를 노출하지 않는다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void hidesVersionsOutsideCurrentBusinessScope(boolean deleted) throws Exception {
        var business = mock(com.team1.portal.domain.business.entity.Business.class);
        when(business.isActive()).thenReturn(true);
        when(businesses.findById(2L)).thenReturn(Optional.of(business));
        if (deleted) {
            when(repository.find(7, 2L, false)).thenReturn(Optional.of(new DocumentRepository.Row(7, "key",
                    document("FILE", 1, Instant.EPOCH))));
        }
        mvc.perform(get("/api/documents/7/versions").param("businessId", "2"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/documents/7/versions/1/file").param("businessId", "2"))
                .andExpect(status().isNotFound());
        when(repository.find(7, null, false)).thenReturn(deleted
                ? Optional.of(new DocumentRepository.Row(7, "key", document("FILE", 1, Instant.EPOCH)))
                : Optional.empty());
        mvc.perform(get("/api/admin/documents/7/deletion-context")).andExpect(status().isNotFound());
        verify(repository, never()).referencingQaCount(anyLong());
        verify(repository, never()).versionCount(anyLong());
        verify(repository, never()).version(anyLong(), anyInt());
    }

    // 복원은 기존 파일을 재사용해 새 판을 만들고 과거·현재 원본을 모두 유지한다.
    @Test
    void restoresOldPdfAsNewRevisionWithoutCopyingFiles() throws Exception {
        var storage = new DocumentFileStorage(directory, DataSize.ofMegabytes(10));
        var old = storage.store(pdf());
        var current = storage.store(pdf());
        when(repository.find(7, null, true)).thenReturn(Optional.of(new DocumentRepository.Row(7, current.key(),
                document("FILE", 2, null))));
        when(repository.version(7, 1)).thenReturn(Optional.of(new DocumentRepository.VersionRow(old.key(),
                new DocumentResponse.Version(1, "FILE", "old.pdf", null, null, 17L, 3,
                        new DocumentResponse.Author("1", "등록자"), Instant.EPOCH, false))));
        mvc.perform(post("/api/admin/documents/7/versions/1/restore").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"contentRevision\":2}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.contentRevision").value(3))
                .andExpect(jsonPath("$.indexStatus").value("PENDING"));
        var order = inOrder(knowledge, repository, audits, events);
        order.verify(knowledge).lockRevision();
        order.verify(repository).find(7, null, true);
        order.verify(repository).version(7, 1);
        order.verify(repository).snapshotVersion(7, 1, Instant.EPOCH);
        order.verify(repository).restoreVersion(7, 1, Instant.EPOCH);
        order.verify(repository).snapshotVersion(7, 1, Instant.EPOCH);
        order.verify(knowledge).advance(Instant.EPOCH);
        order.verify(audits).save(argThat(log -> log.getAction().equals("RESTORE_DOCUMENT_VERSION")
                && log.getAfterData().contains("\"restoredFromRevision\":1")));
        order.verify(events).publishEvent(any(com.team1.portal.domain.document.event.DocumentIndexRequested.class));
        assertEquals(2, fileCount());
        verify(connection).commit();
    }

    // 현재 판·없는 판·LINK 판·유실된 원본·잘못된 판 번호는 복원하지 않는다.
    @ParameterizedTest
    @CsvSource({"current,409", "missing,404", "LINK,409", "missingFile,404", "invalid,400", "stale,409"})
    void rejectsUnavailableRestoreSource(String mode, int expected) throws Exception {
        when(repository.find(7, null, true)).thenReturn(Optional.of(new DocumentRepository.Row(7, "current-key",
                document("FILE", 2, null))));
        if (mode.equals("LINK") || mode.equals("missingFile")) {
            when(repository.version(7, 1)).thenReturn(Optional.of(new DocumentRepository.VersionRow(
                    java.util.UUID.randomUUID() + ".pdf",
                    new DocumentResponse.Version(1, mode.equals("LINK") ? "LINK" : "FILE", "old.pdf", null,
                            null, 17L, 3, new DocumentResponse.Author("1", "등록자"), Instant.EPOCH, false))));
        }
        int target = mode.equals("current") ? 2 : mode.equals("invalid") ? 0 : 1;
        mvc.perform(post("/api/admin/documents/7/versions/" + target + "/restore").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content(mode.equals("stale") ? "{\"contentRevision\":1}" : "{\"contentRevision\":2}"))
                .andExpect(status().is(expected));
        verify(repository, never()).restoreVersion(anyLong(), anyInt(), any());
        verifyNoInteractions(audits, events);
        assertEquals(0, fileCount());
    }

    // 감사 저장이 실패한 복원은 DB 트랜잭션을 롤백하며 공유하는 과거 원본을 삭제하지 않는다.
    @Test
    void rollsBackRestoreWithoutDeletingSharedOriginal() throws Exception {
        var old = new DocumentFileStorage(directory, DataSize.ofMegabytes(10)).store(pdf());
        when(repository.find(7, null, true)).thenReturn(Optional.of(new DocumentRepository.Row(7, old.key(),
                document("FILE", 2, null))));
        when(repository.version(7, 1)).thenReturn(Optional.of(new DocumentRepository.VersionRow(old.key(),
                new DocumentResponse.Version(1, "FILE", "old.pdf", null, null, 17L, 3,
                        new DocumentResponse.Author("1", "등록자"), Instant.EPOCH, false))));
        doThrow(new IllegalStateException("audit failed")).when(audits).save(any());
        mvc.perform(post("/api/admin/documents/7/versions/1/restore").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"contentRevision\":2}"))
                .andExpect(status().isInternalServerError());
        verify(connection).rollback();
        verifyNoInteractions(events);
        assertEquals(1, fileCount());
        assertArrayEquals(pdf().getBytes(), Files.readAllBytes(directory.resolve(old.key())));
    }

    // 교체 전 내용 판을 multipart JSON 파트로 만든다.
    private MockMultipartFile replacementMetadata(int revision) {
        return new MockMultipartFile("metadata", "", "application/json",
                ("{\"contentRevision\":" + revision + "}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    // 조회·처리 테스트에서 공통으로 사용할 경로 없는 메타데이터를 만든다.
    private DocumentResponse document() {
        return document("FILE", 1, null);
    }

    // 현재 내용 판·파일 종류·삭제 상태가 다른 경계 조건의 문서를 만든다.
    private DocumentResponse document(String sourceType, int revision, Instant deletedAt) {
        return new DocumentResponse("7", "안내서", 3, 12L, Instant.EPOCH,
                new DocumentResponse.Author("1", "등록자"), "1", "안내", null, sourceType, "manual.pdf", null,
                "SELECTED", List.of("2"), revision, "READY", null, deletedAt, false);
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

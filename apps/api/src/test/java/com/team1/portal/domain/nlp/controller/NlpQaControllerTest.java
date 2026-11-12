package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.service.NlpManagementValidator;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.nlp.dto.*;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.repository.NlpQaRepository;
import com.team1.portal.domain.nlp.service.NlpQaService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class NlpQaControllerTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final NlpQaRepository repository = mock(NlpQaRepository.class);
    private final NlpKnowledgeStateRepository knowledge = mock(NlpKnowledgeStateRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private MockMvc mvc;

    // 실제 서비스·세션·오류 처리기로 관리자 Q&A 조회를 구성한다.
    @BeforeEach
    void setUp() {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN)));
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));
        when(knowledge.find()).thenReturn(new NlpKnowledgeRevisionResponse(4L, Instant.parse("2026-11-12T00:00:00Z")));
        var service = new NlpQaService(
                repository, knowledge, audits, users, new ObjectMapper(),
                Clock.systemUTC(), new NlpManagementValidator(businesses)
        );
        mvc = MockMvcBuilders.standaloneSetup(new NlpQaController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 등록 JSON의 원문·출처를 연결하고 생성 ID·새 판·캐시 금지를 반환한다.
    @Test
    void createsQa() throws Exception {
        when(knowledge.lockRevision()).thenReturn(4L);
        when(knowledge.advance(any())).thenReturn(5L);
        when(repository.sourceExists(9L)).thenReturn(true);
        when(repository.create(any(), anyList(), eq(9L), any())).thenReturn(7L);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/admin/nlp/qa").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("""
                                {"revision":4,"qaKey":"QA-NEW","question":"질문","answer":"답변",
                                 "businessScope":"ALL","businessIds":[],"sourceDocumentId":"9","sourcePage":3,"active":true}
                                """))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("7")).andExpect(jsonPath("$.revision").value(5));
        verify(repository).create(argThat(request -> request.sourcePage() == 3 && request.answer().equals("답변")),
                eq(List.of()), eq(9L), any());
    }

    // 상세에서 편집한 원문·출처 제거·비활성화를 PUT으로 반영하고 새 판을 반환한다.
    @Test
    void updatesQaAndDeactivates() throws Exception {
        when(knowledge.lockRevision()).thenReturn(4L);
        when(knowledge.advance(any())).thenReturn(5L);
        when(repository.findDetail(7L, 4L)).thenReturn(Optional.of(new NlpQaDetailResponse(
                "7", 4L, "QA-01", "이전", "이전", "SELECTED", List.of("2"), "9", 3, true
        )));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/admin/nlp/qa/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("""
                                {"revision":4,"qaKey":"QA-01","question":"수정 질문","answer":"수정 답변",
                                 "businessScope":"ALL","businessIds":[],"sourceDocumentId":null,"sourcePage":null,"active":false}
                                """))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("7")).andExpect(jsonPath("$.revision").value(5));
        verify(repository).update(eq(7L), argThat(request -> !request.active()
                && request.sourceDocumentId() == null && request.answer().equals("수정 답변")),
                eq(List.of()), isNull(), any());
    }

    // 필수 필드·길이·공개 범위·문서 ID·쪽수의 오류는 DB 잠금 전에 거부한다.
    @ParameterizedTest
    @MethodSource("invalidSaveFields")
    void rejectsInvalidSaveFields(String field, Object value) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of(
                "revision", 4, "qaKey", "QA-NEW", "question", "질문", "answer", "답변",
                "businessScope", "ALL", "businessIds", List.of(), "active", true
        ));
        body.put(field, value);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/admin/nlp/qa").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(new ObjectMapper().writeValueAsString(body)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/admin/nlp/qa/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(new ObjectMapper().writeValueAsString(body)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(repository, knowledge, audits);
    }

    // 등록·수정 입력의 서로 다른 필드 경계를 제공한다.
    private static Stream<Arguments> invalidSaveFields() {
        return Stream.of(
                Arguments.of("revision", 0), Arguments.of("qaKey", " "), Arguments.of("qaKey", "가".repeat(101)),
                Arguments.of("question", " "), Arguments.of("answer", " "), Arguments.of("businessScope", "OTHER"),
                Arguments.of("businessIds", null), Arguments.of("sourceDocumentId", "01"),
                Arguments.of("sourcePage", 0), Arguments.of("active", null)
        );
    }

    // 비활성 Q&A·사업과 삭제된 출처의 관리 정보를 기본 페이지로 반환한다.
    @Test
    void returnsQaBusinessesAndDeletedSource() throws Exception {
        var item = new NlpQaListResponse.Item(
                "7", "QA-01", "질문", "SELECTED",
                List.of(new NlpQaListResponse.Business("2", "사업", false)),
                new NlpQaListResponse.Source("9", "문서", 3, true), false
        );
        when(repository.findAll(any())).thenReturn(new NlpQaListResponse(List.of(item), 0, 20, 1, 1));
        mvc.perform(get("/api/admin/nlp/qa"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].id").value("7"))
                .andExpect(jsonPath("$.items[0].qaKey").value("QA-01"))
                .andExpect(jsonPath("$.items[0].question").value("질문"))
                .andExpect(jsonPath("$.items[0].businessScope").value("SELECTED"))
                .andExpect(jsonPath("$.items[0].businesses[0].id").value("2"))
                .andExpect(jsonPath("$.items[0].businesses[0].active").value(false))
                .andExpect(jsonPath("$.items[0].source.documentId").value("9"))
                .andExpect(jsonPath("$.items[0].source.page").value(3))
                .andExpect(jsonPath("$.items[0].source.deleted").value(true))
                .andExpect(jsonPath("$.items[0].active").value(false))
                .andExpect(jsonPath("$.size").value(20));
        verify(repository).findAll(new NlpPageQuery(0, 20));
        verifyNoInteractions(knowledge);
    }

    // 출처 미지정·쪽수 미지정·쪽수 지정과 비활성 원문을 편집용 판과 함께 반환한다.
    @ParameterizedTest
    @ValueSource(strings = {"NONE", "DOCUMENT", "PAGE"})
    void returnsDetailAndKnowledgeRevision(String source) throws Exception {
        String document = source.equals("NONE") ? null : "9";
        Integer page = source.equals("PAGE") ? 3 : null;
        when(repository.findDetail(7L, 4L)).thenReturn(Optional.of(new NlpQaDetailResponse(
                "7", 4L, "QA-01", "질문\n원문", "답변\n원문", "ALL", List.of(), document, page, false
        )));
        mvc.perform(get("/api/admin/nlp/qa/7"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("7"))
                .andExpect(jsonPath("$.revision").value(4))
                .andExpect(jsonPath("$.qaKey").value("QA-01"))
                .andExpect(jsonPath("$.question").value("질문\n원문"))
                .andExpect(jsonPath("$.answer").value("답변\n원문"))
                .andExpect(jsonPath("$.businessIds").isEmpty())
                .andExpect(jsonPath("$.sourceDocumentId").value(document))
                .andExpect(jsonPath("$.sourcePage").value(page))
                .andExpect(jsonPath("$.active").value(false));
        var order = inOrder(knowledge, repository);
        order.verify(knowledge).find();
        order.verify(repository).findDetail(7L, 4L);
        verify(knowledge, never()).lockRevision();
        verify(knowledge, never()).advance(any());
    }

    // 없는 Q&A는 출처가 없는 정상 Q&A와 구분해 404로 응답한다.
    @Test
    void rejectsMissingQa() throws Exception {
        mvc.perform(get("/api/admin/nlp/qa/999"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // 잘못된 페이지·크기·오프셋은 저장소 접근 전에 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"page=-1", "size=0", "size=101", "page=2147483647&size=100", "page=abc"})
    void rejectsInvalidPages(String query) throws Exception {
        mvc.perform(get("/api/admin/nlp/qa?" + query))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(repository, knowledge);
    }

    // Q&A ID의 형식·정수 범위를 상세 조회 전에 확인한다.
    @ParameterizedTest
    @ValueSource(strings = {"0", "01", "-1", "abc", "9223372036854775808"})
    void rejectsInvalidIds(String id) throws Exception {
        mvc.perform(get("/api/admin/nlp/qa/" + id))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value("qaId"));
        verifyNoInteractions(repository, knowledge);
    }

    // 리더·담당자·관리자 화면 열람 전용은 관리용 Q&A 원문을 조회하지 못한다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"LEADER", "ASSIGNEE", "VIEWER"})
    void requiresActualAdmin(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(role)));
        mvc.perform(get("/api/admin/nlp/qa"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(get("/api/admin/nlp/qa/7"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/admin/nlp/qa").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("""
                                {"revision":4,"qaKey":"QA-NEW","question":"질문","answer":"답변",
                                 "businessScope":"ALL","businessIds":[],"active":true}
                                """))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/admin/nlp/qa/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("""
                                {"revision":4,"qaKey":"QA-NEW","question":"질문","answer":"답변",
                                 "businessScope":"ALL","businessIds":[],"active":false}
                                """))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        verifyNoInteractions(repository, knowledge, audits);
    }

    // 세션이 없으면 목록·상세의 원문에 접근할 수 없다.
    @Test
    void requiresSession() throws Exception {
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/admin/nlp/qa")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/nlp/qa/7")).andExpect(status().isUnauthorized());
        verifyNoInteractions(repository, knowledge);
    }

    // 실제 관리자와 관리자 화면 열람 전용을 구분한 인증 정보를 구성한다.
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo(
                "1", "test@example.com", "시험", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null))
        );
    }
}

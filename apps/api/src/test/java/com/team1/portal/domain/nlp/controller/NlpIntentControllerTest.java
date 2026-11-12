package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.service.NlpManagementValidator;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.nlp.dto.NlpIntentExamplesResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentListResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentUpdateRequest;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeRevisionResponse;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.repository.NlpIntentRepository.IntentState;
import com.team1.portal.domain.nlp.repository.NlpIntentRepository;
import com.team1.portal.domain.nlp.service.NlpIntentService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class NlpIntentControllerTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final NlpIntentRepository repository = mock(NlpIntentRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository knowledge =
            mock(com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository.class);
    private final com.team1.portal.domain.user.repository.UserRepository users =
            mock(com.team1.portal.domain.user.repository.UserRepository.class);
    private MockMvc mvc;

    // 실제 서비스·세션·오류 처리기로 관리 API의 진입 경로를 구성한다.
    @BeforeEach
    void setUp() {
        when(knowledge.find()).thenReturn(new NlpKnowledgeRevisionResponse(4L, Instant.parse("2026-11-12T00:00:00Z")));
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN)));
        mvc = MockMvcBuilders.standaloneSetup(new NlpIntentController(new NlpIntentService(repository,
                        knowledge,
                        mock(com.team1.portal.domain.audit.repository.AuditLogRepository.class),
                        users,
                        new tools.jackson.databind.ObjectMapper(), java.time.Clock.systemUTC(),
                        new NlpManagementValidator(businesses))))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 편집용 필드와 대상별 연결·비활성·빈 예시 및 페이지 크기를 넘는 전체 예시를 반환한다.
    @ParameterizedTest
    @ValueSource(strings = {"QA", "DOC", "SCREEN"})
    void returnsDetailWithRevisionAndAllExamples(String type) throws Exception {
        String qaId = type.equals("QA") ? "8" : null;
        String documentId = type.equals("DOC") ? "9" : null;
        String path = type.equals("SCREEN") ? "/my-tasks" : null;
        int count = type.equals("SCREEN") ? 105 : type.equals("QA") ? 0 : 1;
        when(repository.findState(7L)).thenReturn(Optional.of(new IntentState(
                "test", "시험", "SELECTED", List.of(2L), type, qaId, documentId, path, false
        )));
        var examples = IntStream.rangeClosed(1, count)
                .mapToObj(index -> new NlpIntentExamplesResponse.Example(Integer.toString(index), "질문 " + index)).toList();
        when(repository.findAllExamples(7L)).thenReturn(examples);
        var response = mvc.perform(get("/api/admin/nlp/intents/7"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("7"))
                .andExpect(jsonPath("$.revision").value(4))
                .andExpect(jsonPath("$.intentKey").value("test"))
                .andExpect(jsonPath("$.name").value("시험"))
                .andExpect(jsonPath("$.businessScope").value("SELECTED"))
                .andExpect(jsonPath("$.businessIds[0]").value("2"))
                .andExpect(jsonPath("$.targetType").value(type))
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.examples.length()").value(count));
        response.andExpect(jsonPath("$.qaId").value(qaId))
                .andExpect(jsonPath("$.documentId").value(documentId))
                .andExpect(jsonPath("$.path").value(path));
        if (count > 0) {
            response.andExpect(jsonPath("$.examples[" + (count - 1) + "].id").value(Integer.toString(count)));
        }
        var order = inOrder(knowledge, repository);
        order.verify(knowledge).find();
        order.verify(repository).findState(7L);
        order.verify(repository).findAllExamples(7L);
        verify(knowledge, never()).lockRevision();
        verify(knowledge, never()).advance(any());
        verify(repository, never()).findExamples(anyLong(), any());
    }

    // 실제 요청 JSON으로 등록하고 생성 ID·새 판·캐시 금지를 반환한다.
    @Test
    void createsIntent() throws Exception {
        when(knowledge.lockRevision()).thenReturn(1L);
        when(knowledge.advance(any())).thenReturn(2L);
        when(repository.create(any(), eq(List.of()), any())).thenReturn(7L);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/admin/nlp/intents").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("""
                                {"revision":1,"intentKey":"test","name":"시험","businessScope":"ALL",
                                 "businessIds":[],"targetType":"SCREEN","path":"/tasks",
                                 "active":true,"examples":["질문"]}
                                """))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("7")).andExpect(jsonPath("$.revision").value(2));
    }

    // 의도·예시 수정 JSON을 함께 저장하고 신규 예시 ID와 새 판을 반환한다.
    @Test
    void updatesIntent() throws Exception {
        when(knowledge.lockRevision()).thenReturn(1L);
        when(knowledge.advance(any())).thenReturn(2L);
        when(repository.findState(7L)).thenReturn(Optional.of(new IntentState(
                "test", "이전", "ALL", List.of(), "SCREEN", null, null, "/old", true
        )));
        when(repository.findAllExamples(7L)).thenReturn(List.of(new NlpIntentExamplesResponse.Example("10", "이전")));
        when(repository.replaceExamples(eq(7L), anyList(), anyList(), any())).thenReturn(List.of(
                new NlpIntentExamplesResponse.Example("10", "수정"),
                new NlpIntentExamplesResponse.Example("11", "신규")
        ));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/admin/nlp/intents/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("""
                                {"revision":1,"intentKey":"test","name":"변경","businessScope":"ALL",
                                 "businessIds":[],"targetType":"SCREEN","path":"/tasks","active":false,
                                 "examples":[{"id":"10","example":"수정"},{"example":"신규"}]}
                                """))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.id").value("7")).andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.examples[0].id").value("10"))
                .andExpect(jsonPath("$.examples[1].id").value("11"));
        verify(repository).update(eq(7L), argThat(state -> !state.active() && state.path().equals("/tasks")), any());
        verify(repository).replaceExamples(eq(7L), anyList(), eq(List.of(
                new NlpIntentUpdateRequest.Example("10", "수정"),
                new NlpIntentUpdateRequest.Example(null, "신규")
        )), any());
    }

    // 통합 수정의 예시 목록 누락·null 항목·빈 원문·잘못된 ID·길이 초과를 HTTP 단계에서 거부한다.
    @ParameterizedTest
    @MethodSource("invalidExampleBodies")
    void rejectsInvalidExampleBodies(String examples) throws Exception {
        String body = """
                {"revision":1,"intentKey":"test","name":"시험","businessScope":"ALL",
                 "businessIds":[],"targetType":"SCREEN","path":"/tasks","active":true,"examples":%s}
                """.formatted(examples);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/admin/nlp/intents/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(repository, knowledge);
    }

    // 필수 목록과 중첩 예시 필드의 경계 입력을 제공한다.
    private static Stream<String> invalidExampleBodies() {
        return Stream.of(
                "null", "[null]", "[{\"example\":\" \"}]", "[{\"id\":\"01\",\"example\":\"질문\"}]",
                "[{\"example\":\"" + "가".repeat(501) + "\"}]"
        );
    }

    // 등록·수정 요청의 필수 입력 누락은 HTTP 입력 단계에서 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"revision\":1,\"examples\":[\" \"]}"})
    void rejectsMissingWriteFields(String body) throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/admin/nlp/intents").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/admin/nlp/intents/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(repository);
    }

    // 의도와 대상·비활성 사업·예시 수를 문자열 ID와 기본 페이지로 반환한다.
    @Test
    void returnsIntentTargetsAndBusinesses() throws Exception {
        var item = new NlpIntentListResponse.Item(
                "1", "annual_leave", "연차 신청", "SELECTED",
                List.of(new NlpIntentListResponse.Business("2", "사업 2", false)),
                new NlpIntentListResponse.Target("QA", "9", "QA-01", null, null, null), false, 2
        );
        when(repository.findAll(any())).thenReturn(new NlpIntentListResponse(List.of(item), 0, 20, 1, 1));

        mvc.perform(get("/api/admin/nlp/intents"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items[0].id").value("1"))
                .andExpect(jsonPath("$.items[0].target.qaKey").value("QA-01"))
                .andExpect(jsonPath("$.items[0].target.qaId").value("9"))
                .andExpect(jsonPath("$.items[0].businesses[0].active").value(false))
                .andExpect(jsonPath("$.items[0].active").value(false))
                .andExpect(jsonPath("$.items[0].exampleCount").value(2))
                .andExpect(jsonPath("$.size").value(20));
        verify(repository).findAll(new NlpPageQuery(0, 20));
    }

    // 예시 페이지 조건과 문자열 ID·전체 건수를 HTTP 응답으로 연결한다.
    @Test
    void returnsExamplePage() throws Exception {
        when(repository.findExamples(1L, new NlpPageQuery(1, 1))).thenReturn(Optional.of(
                new NlpIntentExamplesResponse("1",
                        List.of(new NlpIntentExamplesResponse.Example("11", "연차 신청은 어디서 하나요?")),
                        1, 1, 2, 2)
        ));
        mvc.perform(get("/api/admin/nlp/intents/1/examples").param("page", "1").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value("11"))
                .andExpect(jsonPath("$.page").value(1)).andExpect(jsonPath("$.totalElements").value(2));
    }

    // 없는 의도는 예시가 없는 정상 의도와 구분해 404를 반환한다.
    @Test
    void rejectsMissingIntent() throws Exception {
        mvc.perform(get("/api/admin/nlp/intents/999"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mvc.perform(get("/api/admin/nlp/intents/999/examples"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    // 두 관리 목록의 잘못된 페이지·크기·과도한 오프셋은 DB 조회 전에 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"page=-1", "size=0", "size=101", "page=2147483647&size=100", "page=abc"})
    void rejectsInvalidPages(String query) throws Exception {
        mvc.perform(get("/api/admin/nlp/intents?" + query))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(get("/api/admin/nlp/intents/1/examples?" + query))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(repository);
    }

    // 의도 ID의 형식과 Long 범위를 벗어난 입력을 필드 오류로 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"0", "01", "-1", "abc", "9223372036854775808"})
    void rejectsInvalidIntentIds(String id) throws Exception {
        mvc.perform(get("/api/admin/nlp/intents/" + id))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value("intentId"));
        mvc.perform(get("/api/admin/nlp/intents/" + id + "/examples"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value("intentId"));
        verifyNoInteractions(repository);
    }

    // 리더·담당자·관리자 화면 열람 전용은 의도 목록·편집 상세·예시를 조회하지 못한다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"LEADER", "ASSIGNEE", "VIEWER"})
    void requiresActualAdminForIntentReads(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(role)));
        mvc.perform(get("/api/admin/nlp/intents"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(get("/api/admin/nlp/intents/1"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(get("/api/admin/nlp/intents/1/examples"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        verifyNoInteractions(repository);
    }

    // 관리자 화면 열람 권한과 실제 관리자 역할을 구분한 계정을 만든다.
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo(
                "1", "test@example.com", "시험", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null))
        );
    }
}

package com.team1.portal.domain.task.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.task.dto.BulkReviewTaskRequest;
import com.team1.portal.domain.task.dto.BulkReviewTaskResponse;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.dto.TaskActionQuery;
import com.team1.portal.domain.task.dto.TaskActionResponse;
import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.service.TaskCancellationService;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.task.service.TaskReviewService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TaskControllerTest {
    private final TaskReadService service = mock(TaskReadService.class);
    private final com.team1.portal.domain.task.service.TaskCompletionService completion =
            mock(com.team1.portal.domain.task.service.TaskCompletionService.class);
    private final TaskReviewService review =
            mock(TaskReviewService.class);
    private final TaskCancellationService cancellation =
            mock(TaskCancellationService.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 인증 인터셉터·공통 오류 처리기를 사용한 조회 HTTP 시험 준비
    @BeforeEach
    void setUp() {
        var user = new AuthResponse.UserInfo("1", "user@example.com", "사용자", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(
                        UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        when(session.currentUser(any())).thenReturn(new AuthResponse(user));
        mvc = MockMvcBuilders.standaloneSetup(new TaskController(service, completion, review, cancellation))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 일괄 요청의 중첩 필드·건수 제한은 서비스 호출 전에 HTTP 입력 오류로 반환한다.
    @ParameterizedTest
    @ValueSource(strings = {
            "{\"items\":[]}",
            "{\"items\":[null]}",
            "{\"items\":[{\"taskId\":\"0\",\"version\":0,\"requestId\":\"a3000000-0000-0000-0000-000000000001\"}]}",
            "{\"items\":[{\"taskId\":\"20\",\"version\":-1,\"requestId\":\"a3000000-0000-0000-0000-000000000001\"}]}",
            "{\"items\":[{\"taskId\":\"20\",\"version\":0}]}"
    })
    void rejectsInvalidBulkReviewBody(String body) throws Exception {
        mvc.perform(post("/api/tasks/bulk-review").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verify(review, never()).reviewBulk(any(), any());
    }

    // 일괄 경로에 바인딩된 업무별 버전·UUID·정규화 메모와 응답 구조를 확인한다.
    @Test
    void bindsBulkReviewAndRejectsMoreThanHundredItems() throws Exception {
        when(review.reviewBulk(any(), any())).thenReturn(
                new BulkReviewTaskResponse(List.of()));
        String item = "{\"taskId\":\"20\",\"version\":1,"
                + "\"requestId\":\"a3000000-0000-0000-0000-000000000001\",\"memo\":\" 확인 \"}";
        mvc.perform(post("/api/tasks/bulk-review").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"items\":[" + item + "]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isArray());
        var captor = ArgumentCaptor.forClass(BulkReviewTaskRequest.class);
        verify(review).reviewBulk(any(), captor.capture());
        assertEquals("20", captor.getValue().items().getFirst().taskId());
        assertEquals(1L, captor.getValue().items().getFirst().version());
        assertEquals("확인", captor.getValue().items().getFirst().memo());
        clearInvocations(review);
        mvc.perform(post("/api/tasks/bulk-review").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("{\"items\":[" + String.join(",", Collections.nCopies(101, item)) + "]}"))
                .andExpect(status().isBadRequest());
        verify(review, never()).reviewBulk(any(), any());
    }

    // 업무별 처리 오류는 HTTP 상태·코드와 실패 항목 인덱스를 함께 반환한다.
    @ParameterizedTest
    @ValueSource(strings = {"ACCESS_DENIED", "NOT_FOUND", "CONFLICT"})
    void returnsBulkFailureItem(String code) throws Exception {
        var error = ErrorCode.valueOf(code);
        when(review.reviewBulk(any(), any())).thenThrow(new BusinessException(error, List.of(
                new ErrorResponse.FieldError("items[0]", error.getMessage()))));
        mvc.perform(post("/api/tasks/bulk-review").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("""
                                {"items":[{"taskId":"20","version":1,
                                "requestId":"a3000000-0000-0000-0000-000000000001"}]}
                                """))
                .andExpect(status().is(error.getStatus().value()))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("items[0]"))
                .andExpect(jsonPath("$.fieldErrors[0].message").value(error.getMessage()));
    }

    // 이력 페이지 기본값·JSON ID·역할을 노출하고 내부 요청·스냅샷은 반환하지 않음
    @Test
    void bindsHistoryPageAndSerializesActor() throws Exception {
        var action = new TaskActionResponse.ActionInfo(
                "30", "CANCEL_COMPLETION",
                new TaskActionResponse.ActorInfo("1", "관리자", UserRoleType.ADMIN),
                "29", null, "취소 사유", java.time.Instant.parse("2027-04-01T00:00:00Z"));
        when(service.history(any(), eq("20"), any())).thenReturn(
                new TaskActionResponse(List.of(action), 0, 20, 1, 1));
        mvc.perform(get("/api/tasks/20/actions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value("30"))
                .andExpect(jsonPath("$.items[0].actor.role").value("ADMIN"))
                .andExpect(jsonPath("$.items[0].targetActionLogId").value("29"))
                .andExpect(jsonPath("$.items[0].requestId").doesNotExist())
                .andExpect(jsonPath("$.items[0].taskSnapshot").doesNotExist());
        var query = ArgumentCaptor.forClass(TaskActionQuery.class);
        verify(service).history(any(), eq("20"), query.capture());
        assertEquals(0, query.getValue().page());
        assertEquals(20, query.getValue().size());
    }

    // 음수·과대 페이지 크기와 숫자가 아닌 페이지는 이력 서비스 호출 전 거부
    @Test
    void rejectsInvalidHistoryPagination() throws Exception {
        for (String query : List.of("page=-1", "size=0", "size=101", "page=x")) {
            mvc.perform(get("/api/tasks/20/actions?" + query)).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(service);
    }

    // 확인 요청도 version·UUID·정규화 메모를 전달하고 현재 업무 응답 반환
    @Test
    void bindsReviewRequest() throws Exception {
        when(review.review(any(), eq("20"), any())).thenReturn(new TaskResponse(null));
        mvc.perform(post("/api/tasks/20/review").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("{\"version\":1,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\",\"memo\":\" 확인 \"}"))
                .andExpect(status().isOk());
        var request = ArgumentCaptor.forClass(ReviewTaskRequest.class);
        verify(review).review(any(), eq("20"), request.capture());
        assertEquals(1L, request.getValue().version());
        assertEquals("확인", request.getValue().memo());
    }

    // 확인 API도 누락·잘못된 UUID·음수 버전·과도한 메모를 400으로 거부
    @Test
    void rejectsInvalidReviewInput() throws Exception {
        for (String body : List.of("{}",
                "{\"version\":-1,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\"}",
                "{\"version\":1,\"requestId\":\"invalid\"}",
                "{\"version\":1,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\",\"memo\":\"" + "가".repeat(501) + "\"}")) {
            mvc.perform(post("/api/tasks/20/review").header("Origin", "http://localhost:5173")
                            .contentType("application/json").content(body))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(review);
    }

    // 확인의 Origin 필터와 권한·상태 오류를 공통 HTTP 코드로 반환
    @Test
    void reviewRequiresOriginAndPreservesErrors() throws Exception {
        String body = "{\"version\":1,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\"}";
        mvc.perform(post("/api/tasks/20/review").contentType("application/json").content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        when(review.review(any(), anyString(), any())).thenThrow(new BusinessException(ErrorCode.ACCESS_DENIED));
        mvc.perform(post("/api/tasks/20/review").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        doThrow(new BusinessException(ErrorCode.CONFLICT)).when(review).review(any(), anyString(), any());
        mvc.perform(post("/api/tasks/20/review").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
    }

    // 두 취소 경로에 필수 대상 ID·최초 버전·정규화 메모를 전달
    @Test
    void bindsCancellationRequests() throws Exception {
        when(cancellation.cancelCompletion(any(), eq("20"), any())).thenReturn(new TaskResponse(null));
        when(cancellation.cancelReview(any(), eq("20"), any())).thenReturn(new TaskResponse(null));
        for (String path : List.of("cancel-completion", "cancel-review")) {
            mvc.perform(post("/api/tasks/20/" + path).header("Origin", "http://localhost:5173")
                            .contentType("application/json")
                            .content("{\"version\":2,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\",\"targetActionLogId\":\"30\",\"memo\":\" 취소 \"}"))
                    .andExpect(status().isOk());
        }
        var request = ArgumentCaptor.forClass(CancelTaskRequest.class);
        verify(cancellation).cancelCompletion(any(), eq("20"), request.capture());
        assertEquals("30", request.getValue().targetActionLogId());
        assertEquals("취소", request.getValue().memo());
        assertEquals(2L, request.getValue().version());
    }

    // 취소 경로는 빈 대상·잘못된 버전·UUID·긴 메모와 Origin 누락을 거부
    @Test
    void rejectsInvalidCancellationRequestsAndOrigin() throws Exception {
        for (String path : List.of("cancel-completion", "cancel-review")) {
            for (String body : List.of("{}", "{\"targetActionLogId\":\"0\"}",
                    "{\"version\":-1,\"requestId\":\"bad\",\"targetActionLogId\":\"30\"}")) {
                mvc.perform(post("/api/tasks/20/" + path).header("Origin", "http://localhost:5173")
                                .contentType("application/json").content(body))
                        .andExpect(status().isBadRequest());
            }
            mvc.perform(post("/api/tasks/20/" + path).contentType("application/json").content("{}"))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        }
        verifyNoInteractions(cancellation);
    }

    // 완료 요청의 정규화된 메모와 UUID·버전을 서비스에 전달
    @Test
    void bindsCompletionRequestAndReturnsCurrentTask() throws Exception {
        when(completion.complete(any(), eq("20"), any())).thenReturn(new TaskResponse(null));
        mvc.perform(post("/api/tasks/20/complete").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("{\"version\":0,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\",\"memo\":\" 메모 \"}"))
                .andExpect(status().isOk());
        var request = ArgumentCaptor.forClass(CompleteTaskRequest.class);
        verify(completion).complete(any(), eq("20"), request.capture());
        assertEquals("메모", request.getValue().memo());
        assertEquals(0L, request.getValue().version());
    }

    // 누락·음수 버전·잘못된 UUID·긴 메모는 상태 처리 전에 400
    @Test
    void rejectsInvalidCompletionInput() throws Exception {
        for (String body : List.of("{}",
                "{\"version\":-1,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\"}",
                "{\"version\":0,\"requestId\":\"invalid\"}",
                "{\"version\":0,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\",\"memo\":\"" + "가".repeat(501) + "\"}")) {
            mvc.perform(post("/api/tasks/20/complete").header("Origin", "http://localhost:5173")
                            .contentType("application/json").content(body))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(completion);
    }

    // 완료 요청도 Origin 검사를 적용하고 상태 충돌은 세션 종료 없이 409 반환
    @Test
    void completionRequiresOriginAndPreservesConflictResponse() throws Exception {
        String body = "{\"version\":0,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\"}";
        mvc.perform(post("/api/tasks/20/complete").contentType("application/json").content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        when(completion.complete(any(), anyString(), any())).thenThrow(new BusinessException(ErrorCode.CONFLICT));
        mvc.perform(post("/api/tasks/20/complete").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
    }

    // 선택 파라미터 생략의 기본값과 ISO 날짜 쿼리 바인딩 검사
    @Test
    void bindsDefaultsAndIsoDates() throws Exception {
        when(service.list(any(), any())).thenReturn(new TaskResponse.TaskPage(List.of(), 0, 20, 0, 0));
        mvc.perform(get("/api/tasks").param("businessId", "1").param("dueDateFrom", "2027-03-31").param("tagId", "7"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        var query = ArgumentCaptor.forClass(TaskQuery.class);
        verify(service).list(any(), query.capture());
        assertEquals("mine", query.getValue().scope());
        assertEquals(0, query.getValue().page());
        assertEquals(20, query.getValue().size());
        assertEquals(LocalDate.of(2027, 3, 31), query.getValue().dueDateFrom());
        assertEquals("7", query.getValue().tagId());
    }

    // 필수값·범위·상태·페이지 오류는 서비스 호출 전에400
    @Test
    void validatesQueryParameters() throws Exception {
        mvc.perform(get("/api/tasks")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/tasks").param("businessId", "1").param("scope", "any"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/tasks").param("businessId", "1").param("status", "UNKNOWN"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/tasks").param("businessId", "1").param("page", "-1"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/tasks").param("businessId", "1").param("tagId", "0"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value("tagId"));
        verifyNoInteractions(service);
    }

    // record 쿼리의 날짜·숫자 변환 실패는 내부 예외 대신 동일한 한국어 문구 반환
    @Test
    void normalizesQueryBindingErrors() throws Exception {
        for (String[] input : List.of(
                new String[]{"dueDateFrom", "2027-02-30"},
                new String[]{"page", "oops"},
                new String[]{"size", "oops"}
        )) {
            mvc.perform(get("/api/tasks").param("businessId", "1").param(input[0], input[1]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value(input[0]))
                    .andExpect(jsonPath("$.fieldErrors[0].message").value("입력 형식을 확인해 주세요."));
        }
        verifyNoInteractions(service);
    }

    // 세션 없음과 권한 밖 상세를 공통401·403으로 구분
    @Test
    void returnsAuthenticationAndAccessErrors() throws Exception {
        when(service.detail(any(), eq("101"))).thenThrow(new BusinessException(ErrorCode.ACCESS_DENIED));
        mvc.perform(get("/api/tasks/101")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/tasks").param("businessId", "1"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }
}

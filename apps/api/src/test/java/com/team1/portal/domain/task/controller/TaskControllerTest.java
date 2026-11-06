package com.team1.portal.domain.task.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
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
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 인증 인터셉터·공통 오류 처리기를 사용한 조회 HTTP 시험 준비
    @BeforeEach
    void setUp() {
        var user = new AuthResponse.UserInfo("1", "user@example.com", "사용자", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(
                        UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        when(session.currentUser(any())).thenReturn(new AuthResponse(user));
        mvc = MockMvcBuilders.standaloneSetup(new TaskController(service, completion))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // 완료 요청의 정규화된 메모와 UUID·버전을 서비스에 전달
    @Test
    void bindsCompletionRequestAndReturnsCurrentTask() throws Exception {
        when(completion.complete(any(), eq("20"), any())).thenReturn(new TaskResponse(null));
        mvc.perform(post("/api/tasks/20/complete").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("{\"version\":0,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\",\"memo\":\" 메모 \"}"))
                .andExpect(status().isOk());
        var request = ArgumentCaptor.forClass(com.team1.portal.domain.task.dto.CompleteTaskRequest.class);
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
                "{\"version\":0,\"requestId\":\"6fc59a9e-9d29-4f05-a9c4-791de664cc9f\",\"memo\":\"" + "가".repeat(2001) + "\"}")) {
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
        mvc.perform(get("/api/tasks").param("businessId", "1").param("dueDateFrom", "2027-03-31"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        var query = ArgumentCaptor.forClass(TaskQuery.class);
        verify(service).list(any(), query.capture());
        assertEquals("mine", query.getValue().scope());
        assertEquals(0, query.getValue().page());
        assertEquals(20, query.getValue().size());
        assertEquals(LocalDate.of(2027, 3, 31), query.getValue().dueDateFrom());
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

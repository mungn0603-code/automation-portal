package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.course.service.CourseImportService;
import com.team1.portal.domain.course.dto.CourseImportResponse;
import com.team1.portal.domain.course.dto.CancelCourseImportRequest;
import org.springframework.http.MediaType;
import com.team1.portal.domain.course.entity.CourseImportRow;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class CourseImportControllerTest {
    private final CourseImportService service = mock(CourseImportService.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 인증·Origin 인터셉터와 공통 오류 처리기를 포함한 HTTP 시험 준비
    @BeforeEach
    void setUp() {
        var user = new AuthResponse.UserInfo("1", "admin@example.com", "관리자", UserStatus.ACTIVE, null,
                List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        when(session.currentUser(any())).thenReturn(new AuthResponse(user));
        mvc = MockMvcBuilders.standaloneSetup(new CourseImportController(service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    // multipart 파일과 사업·dryRun 값을 명세 경로의 서비스 입력으로 전달
    @Test
    void bindsMultipartUpload() throws Exception {
        var file = new MockMultipartFile("file", "courses.csv", "text/csv", new byte[]{1});
        mvc.perform(multipart("/api/admin/courses/import").file(file)
                        .header("Origin", "http://localhost:5173").param("businessId", "1").param("dryRun", "true"))
                .andExpect(status().isOk());
        verify(service).upload(any(), eq("1"), eq("true"), eq(file));
    }

    // 업로드 Origin 누락과 미인증 요청은 서비스에 도달하지 않음
    @Test
    void rejectsMissingOriginAndSession() throws Exception {
        mvc.perform(multipart("/api/admin/courses/import"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(get("/api/admin/imports/51")).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    // 행·누락 목록의 기본 페이지와 명시적 페이지를 각 조회 경로에 전달
    @Test
    void bindsReadRoutesAndPagination() throws Exception {
        mvc.perform(get("/api/admin/imports/51")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/imports/51/rows")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/imports/51/missing-courses").param("page", "2").param("size", "5"))
                .andExpect(status().isOk());
        verify(service).detail(any(), eq("51"));
        verify(service).rows(any(), eq("51"), eq(0), eq(20));
        verify(service).missingCourses(any(), eq("51"), eq(2), eq(5));
    }

    // 공개 행은 문자열 과정 ID와 판정만 내리고 내부 적용 입력은 JSON에 포함하지 않음
    @Test
    void returnsPublicRowShapeWithStringIds() throws Exception {
        var row = new CourseImportResponse.Row(4, "C-old", CourseImportRow.Disposition.UNCHANGED,
                "21", 3L, List.of(), List.of(), List.of());
        when(service.rows(any(), eq("51"), eq(0), eq(20)))
                .thenReturn(new CourseImportResponse.RowPage(List.of(row), 0, 20, 1, 1));
        mvc.perform(get("/api/admin/imports/51/rows"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].courseId").value("21"))
                .andExpect(jsonPath("$.items[0].rowNumber").value(4))
                .andExpect(jsonPath("$.items[0].disposition").value("UNCHANGED"))
                .andExpect(jsonPath("$.items[0].normalizedInput").doesNotExist())
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    // 페이지 바인딩 실패와 파일 제한 예외는 내부 내용을 숨긴 공통 400
    @Test
    void returnsValidationErrorsForMalformedPageAndMultipartLimit() throws Exception {
        mvc.perform(get("/api/admin/imports/51/rows").param("page", "bad"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        when(service.upload(any(), anyString(), anyString(), any()))
                .thenThrow(new MaxUploadSizeExceededException(10 * 1024 * 1024));
        mvc.perform(multipart("/api/admin/courses/import").header("Origin", "http://localhost:5173"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("file"));
    }

    // 취소 version은 필수 0 이상이며 올바른 요청만 서비스에 전달
    @Test
    void validatesCancellationVersion() throws Exception {
        for (String body : List.of("{}", "{\"version\":null}", "{\"version\":-1}")) {
            mvc.perform(post("/api/admin/imports/51/cancel").header("Origin", "http://localhost:5173")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
        verifyNoInteractions(service);
        mvc.perform(post("/api/admin/imports/51/cancel").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isOk());
        verify(service).cancel(any(), eq("51"), eq(new CancelCourseImportRequest(0L)));
    }

    // 취소도 Origin과 세션을 검사하고 서비스의 상태 충돌은 공통409로 반환
    @Test
    void protectsCancellationAndReturnsConflicts() throws Exception {
        mvc.perform(post("/api/admin/imports/51/cancel")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
        when(service.cancel(any(), eq("51"), any())).thenThrow(new BusinessException(ErrorCode.CONFLICT));
        mvc.perform(post("/api/admin/imports/51/cancel").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        when(session.currentUser(any())).thenThrow(new BusinessException(ErrorCode.UNAUTHENTICATED));
        mvc.perform(post("/api/admin/imports/51/cancel").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isUnauthorized());
    }

    // 없는 작업·권한 거부와 저장 실패는 각각 공통 오류 상태로 반환
    @Test
    void preservesServiceErrorStatuses() throws Exception {
        for (var error : List.of(ErrorCode.NOT_FOUND, ErrorCode.ACCESS_DENIED, ErrorCode.INTERNAL_ERROR)) {
            when(service.detail(any(), eq("51"))).thenThrow(new BusinessException(error));
            mvc.perform(get("/api/admin/imports/51"))
                    .andExpect(status().is(error.getStatus().value()))
                    .andExpect(jsonPath("$.code").value(error.name()));
        }
    }
    // 적용 요청은 버전과 빈 배열을 허용하되 누락·음수·빈 키·추가 옵션은 거부
    @Test
    void validatesApplyBodyAndOrigin() throws Exception {
        for (String body : List.of("{}", "{\"version\":-1,\"confirmedWarningKeys\":[]}",
                "{\"version\":0,\"confirmedWarningKeys\":null}",
                "{\"version\":0,\"confirmedWarningKeys\":[\"\"]}",
                "{\"version\":0,\"confirmedWarningKeys\":[],\"skipErrorRows\":true}")) {
            mvc.perform(post("/api/admin/imports/51/apply").header("Origin", "http://localhost:5173")
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        verify(service, never()).apply(any(), anyString(), any());
        mvc.perform(post("/api/admin/imports/51/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"confirmedWarningKeys\":[]}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/imports/51/apply").header("Origin", "http://localhost:5173")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"confirmedWarningKeys\":[]}"))
                .andExpect(status().isOk());
        verify(service).apply(any(), eq("51"), eq(new com.team1.portal.domain.course.dto.ApplyCourseImportRequest(0L, List.of())));
    }

}

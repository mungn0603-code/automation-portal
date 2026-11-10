package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.nlp.dto.QuestionLogResponse;
import com.team1.portal.domain.nlp.service.QuestionLogService;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/questions")
@RequiredArgsConstructor
@Tag(name = "물어보기 관리")
@SecurityRequirement(name = "sessionCookie")
public class QuestionLogController {
    private final QuestionLogService service;

    // 관리자에게 질문·선택 알림의 마스킹된 기록 목록을 제공한다.
    @GetMapping
    @Operation(summary = "질문 기록 목록", description = """
            활성 관리자가 질문 기록을 조회합니다. 열람 전용 관리자 화면 역할은 접근할 수 없습니다.
            사업·결과·요청 종류를 지정하지 않으면 비활성 사업의 과거 기록과 선택 알림도 포함합니다.

            최신 기록 시각·ID 순으로 반환합니다. totalElements는 질문과 선택 알림을 포함한 필터 결과 행 수입니다.
            질문 수만 확인하려면 requestType=QUESTION을 지정합니다.

            마스킹된 질문과 당시 메타데이터만 반환하며 과거 답변·후보 스냅샷은 포함하지 않습니다.
            답 없음 처리·단건 삭제·보관 설정은 아직 지원하지 않습니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "질문 기록 페이지"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 필터·페이지 입력 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<QuestionLogResponse> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute QuestionLogQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(user, query));
    }
}

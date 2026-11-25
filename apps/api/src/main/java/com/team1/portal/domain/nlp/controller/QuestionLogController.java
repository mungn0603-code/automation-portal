package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.nlp.dto.QuestionHandlingResponse;
import com.team1.portal.domain.nlp.dto.QuestionLogResponse;
import com.team1.portal.domain.nlp.dto.QuestionStatsQuery;
import com.team1.portal.domain.nlp.dto.QuestionStatsResponse;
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
            활성 관리자만 조회합니다. 필터 생략 시 비활성 사업과 선택 알림도 포함하며 최신 시각·ID 순으로 반환합니다.

            질문만 조회하려면 requestType=QUESTION, 답 없음 처리 여부는 handled를 지정합니다.
            목록은 마스킹 질문·메타데이터만 반환합니다.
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

    // 관리자에게 최근 기간의 질문 결과·자주 답한 의도·자주 나온 답 없음 질문을 제공한다.
    @GetMapping("/stats")
    @Operation(summary = "질문 통계", description = """
            활성 관리자만 조회합니다. 최근 days일(기본 30, 1~365) 기록을 집계합니다.

            질문 결과 건수는 일반 질문만 세고 선택 알림은 따로 셉니다.
            후보 선택률은 candidateSelected / clarify로 계산합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "질문 통계"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 사업 ID·기간 입력 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<QuestionStatsResponse> stats(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute QuestionStatsQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.stats(user, query));
    }

    // 관리자가 답 없음 한 건을 처리하고 최초 처리자·시각을 반환한다.
    @PostMapping("/{questionId}/handle")
    @Operation(summary = "답 없음 질문 처리", description = """
            활성 관리자가 no_answer 기록 한 건을 처리합니다. 요청 본문은 필요하지 않습니다.

            최초 처리자·시각을 기록하며 중복 요청도 같은 정보를 반환합니다.
            원래 질문 결과는 유지합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "최초 처리 정보. 중복 요청도 같은 정보 반환"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 기록 ID 형식·범위 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403",
                    description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 질문 기록 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 답 없음이 아닌 기록",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<QuestionHandlingResponse> handle(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String questionId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.handle(user, questionId));
    }

    // 관리자가 질문 기록 한 건을 삭제하고 본문 없이 응답한다.
    @DeleteMapping("/{questionId}")
    @Operation(summary = "질문 기록 삭제", description = """
            활성 관리자가 상태·처리 여부와 관계없이 기록 한 건을 영구 삭제합니다.

            없는 기록이나 삭제 후 재요청은 404입니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "삭제 완료"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 기록 ID 형식·범위 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403",
                    description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 질문 기록 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<Void> delete(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String questionId
    ) {
        service.delete(user, questionId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

}

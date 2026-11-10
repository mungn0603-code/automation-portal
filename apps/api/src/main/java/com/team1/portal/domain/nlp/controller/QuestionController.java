package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.nlp.dto.QuestionRequest;
import com.team1.portal.domain.nlp.dto.QuestionResponse;
import com.team1.portal.domain.nlp.service.QuestionService;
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
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/questions")
@RequiredArgsConstructor
@Tag(name = "물어보기")
@SecurityRequirement(name = "sessionCookie")
public class QuestionController {
    private final QuestionService service;

    // 로그인 사용자와 선택 사업의 범위로 질문·선택 알림을 NLP에 전달한다.
    @PostMapping
    @Operation(summary = "물어보기", description = """
            활성 역할 사용자(열람 전용 포함)가 선택 사업의 자료로 질문합니다. 질문은 공백이 아닌 1~500자입니다.

            첫 질문은 conversationId를 생략하고 이후 같은 채팅창에서 응답 ID를 사용합니다.
            후보 선택·해당 없음 알림에는 기존 ID가 필요하며 두 선택을 동시에 보낼 수 없습니다.
            후보 선택 알림의 answer=null은 기존 선택 근거를 유지한다는 의미입니다. 자동 재시도하지 않습니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "질문 결과 또는 선택 알림 결과"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 질문·사업 ID·대화 ID·선택 입력 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 세션 없음·만료",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403",
                    description = "APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ACCESS_DENIED / ORIGIN_NOT_ALLOWED",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없거나 비활성인 사업",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "502", description = "NLP_BAD_RESPONSE: 응답 오류 또는 허용 범위 밖 근거",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "NLP_UNAVAILABLE: 질문 서비스 이용 불가",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "504", description = "NLP_TIMEOUT: 질문 서비스 시간 초과",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<QuestionResponse> ask(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody QuestionRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.ask(user, request));
    }
}

package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.nlp.client.NlpEvalClient;
import com.team1.portal.domain.nlp.dto.NlpEvalRequest;
import com.team1.portal.domain.nlp.dto.NlpEvalResponse;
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
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/nlp/eval")
@RequiredArgsConstructor
@Tag(name = "물어보기 관리")
@SecurityRequirement(name = "sessionCookie")
public class NlpEvalController {
    private final NlpEvalClient client;

    // 관리자가 올린 평가 CSV를 현재 지식으로 재고 상위 3개 포함률과 문항별 결과를 돌려준다. 저장하지 않는다.
    @PostMapping
    @Operation(summary = "물어보기 평가", description = """
            활성 관리자가 question, intent 열의 CSV(200건까지)를 보냅니다.

            NLP가 현재 지식 전체로 묻고 문항별 상위 3개 의도·판정·최고점을 돌려줍니다.
            결과와 질문은 저장하지 않으며 기준값과 대화 문맥은 바꾸지 않습니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "평가 결과"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: CSV 열·건수 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403",
                    description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "502", description = "NLP_BAD_RESPONSE: NLP 응답 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "504", description = "NLP_TIMEOUT: 평가 시간 초과. 질문 수를 줄여 다시 시도",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "NLP_UNAVAILABLE: NLP 연결 실패·다른 평가 진행 중",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<NlpEvalResponse> evaluate(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody NlpEvalRequest request
    ) {
        QuestionLogService.requireAdmin(user);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(client.evaluate(request));
    }
}

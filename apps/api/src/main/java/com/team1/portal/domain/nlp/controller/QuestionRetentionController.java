package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.nlp.dto.QuestionRetentionRequest;
import com.team1.portal.domain.nlp.dto.QuestionRetentionResponse;
import com.team1.portal.domain.nlp.service.QuestionRetentionService;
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
@RequestMapping("/api/admin/questions/retention")
@RequiredArgsConstructor
@Tag(name = "물어보기 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태·변경 요청 Origin 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class QuestionRetentionController {
    private final QuestionRetentionService service;

    // 활성 관리자가 현재 보관 기간과 변경 버전을 확인한다.
    @GetMapping
    @Operation(summary = "질문 기록 보관 설정 조회", description = """
            활성 관리자만 조회합니다.

            retentionDays가 null이면 삭제 안 함입니다.
            """)
    @ApiResponse(responseCode = "200", description = "현재 보관 설정")
    public ResponseEntity<QuestionRetentionResponse> get(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(user));
    }

    // 활성 관리자가 조회 버전으로 보관 설정을 변경한다.
    @PutMapping
    @Operation(summary = "질문 기록 보관 설정 변경", description = """
            활성 관리자가 조회한 version과 보관 일수를 보냅니다. null이면 삭제 안 함으로 설정합니다.

            미처리 답 없음은 보관 기간과 관계없이 보존하며 정리는 설정된 주기에 실행합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "변경한 설정. 같은 값은 버전·변경 정보 유지"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 버전·보관 일수 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 설정 버전 불일치",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<QuestionRetentionResponse> update(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody QuestionRetentionRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.update(user, request));
    }
}

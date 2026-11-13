package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeRevisionResponse;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeSyncResponse;
import com.team1.portal.domain.nlp.service.NlpKnowledgeService;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/nlp/knowledge")
@RequiredArgsConstructor
@Tag(name = "물어보기 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class NlpKnowledgeController {
    private final NlpKnowledgeService service;

    // 관리자에게 지식 관리 요청의 기준이 되는 현재 판을 반환한다.
    @GetMapping
    @Operation(summary = "NLP 지식 판 조회", description = "활성 관리자가 Spring DB의 현재 지식 판을 조회합니다.")
    @ApiResponse(responseCode = "200", description = "Spring 원본 지식 판")
    public ResponseEntity<NlpKnowledgeRevisionResponse> revision(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.revision(user));
    }

    // 마지막 확인된 NLP 판과 현재 원본의 반영 상태를 반환한다.
    @GetMapping("/sync")
    @Operation(summary = "NLP 지식 반영 상태 조회", description = "활성 관리자가 원본 판과 마지막 NLP 반영 상태를 조회합니다.")
    public ResponseEntity<NlpKnowledgeSyncResponse> syncStatus(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.syncStatus(user));
    }

    // 원본 재저장 없이 최신 판의 재전송을 예약한다.
    @PostMapping("/retry")
    @Operation(summary = "NLP 지식 반영 재시도", description = """
            활성 관리자가 최신 원본의 재전송을 예약합니다.

            NLP 판이 더 높아 실패한 경우 확인된 NLP 판보다 높은 새 판으로 현재 Spring 지식을 반영합니다.
            202는 예약 성공이며 반영 결과는 상태 조회에서 확인합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "최신 지식 반영 예약"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 복구할 지식 판 번호 범위 초과")
    })
    public ResponseEntity<Void> retry(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user
    ) {
        service.retry(user);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }
}

package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.dto.NlpQaDetailResponse;
import com.team1.portal.domain.nlp.dto.NlpQaListResponse;
import com.team1.portal.domain.nlp.dto.NlpQaSaveRequest;
import com.team1.portal.domain.nlp.dto.NlpQaSaveResponse;
import com.team1.portal.domain.nlp.service.NlpQaService;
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
@RequestMapping("/api/admin/nlp/qa")
@RequiredArgsConstructor
@Tag(name = "물어보기 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·페이지·등록/수정 입력 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class NlpQaController {
    private final NlpQaService service;

    // Q&A 원문·공개 사업·선택 출처를 등록하고 새 지식 판을 반환한다.
    @PostMapping
    @Operation(summary = "Q&A 등록", description = """
            활성 관리자가 질문·답변과 공개 사업을 지정해 Q&A를 등록합니다. 출처 문서·쪽수는 선택 사항입니다.

            등록 화면에서 조회한 전체 지식 revision을 전달합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "생성한 Q&A ID와 새 지식 판"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 출처 문서 없음·삭제됨",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 판 충돌·Q&A 키 중복",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<NlpQaSaveResponse> create(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody NlpQaSaveRequest request
    ) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(service.create(user, request));
    }

    // Q&A 전체 편집 결과를 저장하며 active=false로 비활성화한다.
    @PutMapping("/{qaId}")
    @Operation(summary = "Q&A 수정·비활성화", description = """
            활성 관리자가 질문·답변·공개 사업·출처·활성 상태를 수정합니다.

            편집 상세에서 받은 revision과 모든 저장 필드를 전달하며 내용이 같으면 판을 유지합니다.

            새로 연결하는 사업·출처만 현재 유효성을 검사하며 기존 연결을 유지한 비활성화도 가능합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "저장한 Q&A ID와 지식 판"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: Q&A·미삭제 출처 문서 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 판 충돌·Q&A 키 중복",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<NlpQaSaveResponse> update(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String qaId,
            @Valid @RequestBody NlpQaSaveRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.update(user, qaId, request));
    }

    // Q&A 관리 목록과 공개 사업·출처를 페이지로 제공한다.
    @GetMapping
    @Operation(summary = "Q&A 목록 조회", description = "활성 관리자가 비활성 Q&A·사업과 삭제된 출처 문서를 포함해 ID 순으로 조회합니다.")
    @ApiResponse(responseCode = "200", description = "Q&A 관리 페이지")
    public ResponseEntity<NlpQaListResponse> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute NlpPageQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(user, query));
    }

    // Q&A 편집에 사용할 원문·공개 범위·출처·지식 판을 함께 제공한다.
    @GetMapping("/{qaId}")
    @Operation(summary = "Q&A 편집 상세 조회", description = """
            활성 관리자가 비활성 Q&A를 포함한 질문·답변·공개 사업·출처와 revision을
            같은 시점 기준으로 조회합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Q&A 원문·편집 정보·지식 판"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: Q&A 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<NlpQaDetailResponse> detail(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String qaId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.detail(user, qaId));
    }
}

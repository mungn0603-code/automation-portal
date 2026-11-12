package com.team1.portal.domain.nlp.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.nlp.dto.NlpIntentCreateRequest;
import com.team1.portal.domain.nlp.dto.NlpIntentCreateResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentDetailResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentExamplesResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentListResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentUpdateRequest;
import com.team1.portal.domain.nlp.dto.NlpIntentUpdateResponse;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.service.NlpIntentService;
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
@RequestMapping("/api/admin/nlp/intents")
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
public class NlpIntentController {
    private final NlpIntentService service;

    // 의도와 초기 예시를 등록하고 변경된 전체 지식 판을 반환한다.
    @PostMapping
    @Operation(summary = "의도·초기 예시 등록", description = """
            활성 관리자가 공개 사업과 QA·DOC·SCREEN 답변 대상을 지정해 의도를 등록합니다.

            조회한 지식 revision을 전달하며 충돌하면 최신 판을 조회한 뒤 다시 요청합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "생성한 의도 ID와 변경된 지식 판"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 답변 대상 없음"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 판 충돌·의도 키 중복")
    })
    public ResponseEntity<NlpIntentCreateResponse> create(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody NlpIntentCreateRequest request
    ) {
        var response = service.create(user, request);
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(response);
    }

    // 의도 정보와 전체 예시를 한 번의 저장으로 반영한다.
    @PutMapping("/{intentId}")
    @Operation(summary = "의도·예시 수정", description = """
            활성 관리자가 의도 정보와 전체 예시를 함께 저장합니다. 기존 예시는 ID를 지정하고 신규는 ID를 생략합니다.

            요청에서 빠진 기존 예시는 삭제됩니다. 페이지 일부가 아닌 전체 예시 목록을 전달해야 합니다.
            기존 예시를 모두 제거하려면 다른 활성 의도에 예시가 남아 있어야 합니다.

            조회한 지식 revision을 전달하며 실제 내용 변경이 있을 때만 판을 증가시킵니다.

            새로 연결하는 사업·대상만 현재 유효성을 검사하며 기존 연결을 유지한 비활성화도 가능합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "의도 ID·지식 판·저장 후 전체 예시"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 의도·답변 대상 없음"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 판 충돌·의도 키 중복·마지막 예시 제거")
    })
    public ResponseEntity<NlpIntentUpdateResponse> update(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String intentId,
            @Valid @RequestBody NlpIntentUpdateRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.update(user, intentId, request));
    }

    // 관리자에게 의도·답변 대상·공개 사업·예시 수를 페이지로 제공한다.
    @GetMapping
    @Operation(summary = "의도 목록 조회", description = "활성 관리자가 비활성 의도·사업을 포함한 목록을 의도 ID 순으로 조회합니다.")
    @ApiResponse(responseCode = "200", description = "의도 관리 페이지")
    public ResponseEntity<NlpIntentListResponse> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute NlpPageQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(user, query));
    }

    // 편집할 의도와 전체 예시·지식 판을 한 번에 제공한다.
    @GetMapping("/{intentId}")
    @Operation(summary = "의도·예시 편집 상세 조회", description = """
            활성 관리자가 비활성을 포함한 의도 정보·전체 예시·revision을 같은 시점 기준으로 조회합니다.

            편집 후 이 응답의 revision과 전체 예시를 통합 수정 API로 전달합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "의도 정보·전체 예시·지식 판"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 의도 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<NlpIntentDetailResponse> detail(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String intentId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.detail(user, intentId));
    }

    // 선택한 의도의 예시 질문을 페이지로 제공한다.
    @GetMapping("/{intentId}/examples")
    @Operation(summary = "의도별 예시 질문 조회", description = "활성 관리자가 예시 ID 순으로 조회하며 예시가 없으면 빈 목록을 반환합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "예시 질문 페이지"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 의도 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<NlpIntentExamplesResponse> examples(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String intentId,
            @Valid @ParameterObject @ModelAttribute NlpPageQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.examples(user, intentId, query));
    }
}

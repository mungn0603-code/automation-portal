package com.team1.portal.domain.tag.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.tag.dto.CreateTagRequest;
import com.team1.portal.domain.tag.dto.TagQuery;
import com.team1.portal.domain.tag.dto.TagResponse;
import com.team1.portal.domain.tag.service.TagService;
import com.team1.portal.domain.tag.service.TagChangeService;
import com.team1.portal.domain.tag.dto.UpdateTagRequest;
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
@RequestMapping("/api/admin/tags")
@RequiredArgsConstructor
@Tag(name = "태그")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 입력·페이지 오류 또는 비활성·없는 사업",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "계정·권한·Origin 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class TagController {
    private final TagService service;
    private final TagChangeService changes;

    // 관리자에게 사업별 태그 등록 결과를 반환한다.
    @PostMapping
    @Operation(summary = "태그 등록", description = "활성 관리자가 활성 사업에 태그를 등록합니다.")
    @ApiResponse(responseCode = "201", description = "등록한 태그")
    @ApiResponse(responseCode = "409", description = "CONFLICT: 같은 사업의 태그 이름 중복",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<TagResponse> create(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody CreateTagRequest request
    ) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore()).body(service.create(user, request));
    }

    // 관리자에게 선택 사업의 태그를 이름·ID 순으로 반환한다.
    @GetMapping
    @Operation(summary = "태그 선택 목록", description = "활성 관리자가 활성 사업의 태그를 이름·ID 오름차순으로 조회합니다.")
    public ResponseEntity<TagResponse.Page> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute TagQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(user, query));
    }
    // 관리자에게 이름 변경·비활성화·재활성화와 업무 반영 결과를 반환한다.
    @PatchMapping("/{tagId}")
    @Operation(summary = "태그 이름·상태 수정", description = """
            활성 관리자가 현재 version과 변경할 name 또는 isActive를 보냅니다.

            이름 변경은 연결된 미완료 업무에 반영하고 완료·확인 건의 당시 이름은 보존합니다.
            비활성화는 기존 연결을 유지하며 새 템플릿 연결만 차단합니다.
            """)
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 태그 없음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "CONFLICT: 오래된 버전 또는 같은 사업의 이름 중복",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<TagResponse.Updated> update(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String tagId,
            @Valid @RequestBody UpdateTagRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(changes.update(user, tagId, request));
    }

}

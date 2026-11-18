package com.team1.portal.domain.document.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.document.dto.*;
import com.team1.portal.domain.document.service.DocumentTypeManagementService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
@RequiredArgsConstructor
@RequestMapping("/api/admin/document-types")
@Tag(name = "목록 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 입력 형식·상태 오류"),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
        @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태·Origin 오류")
})
public class DocumentTypeManagementController {
    private final DocumentTypeManagementService service;

    // 관리자에게 숨긴 문서 종류를 포함한 설정과 현재 참조 집계를 제공한다.
    @GetMapping("/management")
    @Operation(summary = "문서 종류 관리 목록", description = """
            관리자가 state=all(기본)·active·inactive로 조회합니다. 표시 순서·ID순입니다.

            삭제 표시 문서를 포함한 문서 수·사용 여부를 제공합니다.
            """)
    public ResponseEntity<DocumentTypeResponse.DocumentTypeList> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @RequestParam(defaultValue = "all") String state
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.list(user, state));
    }

    // 관리자 문서 종류 추가와 생성 감사를 연결한다.
    @PostMapping
    @Operation(summary = "문서 종류 추가", description = """
            관리자가 이름·표시 순서·활성 여부를 지정합니다. 숨긴 문서 종류도 이름을 예약합니다.

            허용된 Origin이 필요합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "새 문서 종류 설정"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 이름 중복")
    })
    public ResponseEntity<DocumentTypeResponse> create(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody CreateDocumentTypeRequest request
    ) {
        return ResponseEntity.status(201)
                .cacheControl(CacheControl.noStore())
                .body(service.create(user, request));
    }

    // 관리자 이름·순서·숨김 교체 요청에 현재 버전을 적용한다.
    @PutMapping("/{documentTypeId}")
    @Operation(summary = "문서 종류 설정 수정", description = """
            관리자가 현재 version과 이름·표시 순서·활성 여부를 모두 보냅니다. 허용된 Origin이 필요합니다.

            isActive=false는 문서 등록용 선택 목록에서 숨깁니다. 기존 문서 연결은 유지하며 동일 값은 버전·감사를 늘리지 않습니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "저장 후 문서 종류 설정"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 문서 종류"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 이름 중복 또는 오래된 version")
    })
    public ResponseEntity<DocumentTypeResponse> update(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentTypeId,
            @Valid @RequestBody UpdateDocumentTypeRequest request
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.update(user, documentTypeId, request));
    }

    // 참조 없는 문서 종류만 현재 버전으로 삭제한다.
    @DeleteMapping("/{documentTypeId}")
    @Operation(summary = "미사용 문서 종류 삭제", description = """
            관리자가 조회한 version을 보냅니다. 활성·숨김 여부와 무관하게 참조가 없는 문서 종류만 삭제합니다.

            isInUse=true인 문서 종류은 숨김을 사용합니다. 허용된 Origin이 필요합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "삭제된 문서 종류 ID"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 문서 종류"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 사용 중이거나 오래된 version")
    })
    public ResponseEntity<DocumentTypeResponse.Deleted> delete(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentTypeId,
            @Parameter(description = "목록에서 조회한 현재 문서 종류 버전")
            @RequestParam Long version
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.delete(user, documentTypeId, version));
    }
}

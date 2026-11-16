package com.team1.portal.domain.user.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.user.dto.UserManagementQuery;
import com.team1.portal.domain.user.dto.UpdateUserSettingsRequest;
import com.team1.portal.domain.user.service.UserSettingsService;
import com.team1.portal.domain.user.dto.UserManagementResponse;
import com.team1.portal.domain.user.service.UserManagementService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
@RequiredArgsConstructor
@RequestMapping("/api/admin/users")
@Tag(name = "사용자 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·필터·페이지 오류"),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
        @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE")
})
public class UserManagementController {
    private final UserManagementService service;
    private final UserSettingsService settings;

    // 관리자가 상태·조직·역할·검색어로 사용자 목록을 조회한다.
    @GetMapping
    @Operation(summary = "관리자 사용자 목록", description = """
            관리자가 승인 대기·활성·비활성 사용자를 현재 상태·소속 조직·역할과 이름/이메일 부분 검색으로 조회합니다.

            필터 생략은 전체이며 계정 생성 시각·ID 최신순으로 반환합니다. 역할과 영역은 현재 저장된 범위를 제공합니다.
            """)
    @ApiResponse(responseCode = "200", description = "사용자 페이지, 대상이 없으면 빈 목록")
    public ResponseEntity<UserManagementResponse.UserPage> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute UserManagementQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(user, query));
    }

    // 관리자가 선택 사용자의 현재 계정·조직·영역·역할을 조회한다.
    @GetMapping("/{userId}")
    @Operation(summary = "관리자 사용자 상세", description = "관리자가 선택 사용자의 현재 상태·소속 조직·영역·역할을 조회합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "사용자 상세"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 사용자 없음")
    })
    public ResponseEntity<UserManagementResponse> detail(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String userId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.detail(user, userId));
    }

    // 관리자가 기존 사용자의 전체 조직·영역·역할과 활성 상태를 저장한다.
    @PutMapping("/{userId}/settings")
    @Operation(summary = "사용자 설정 변경", description = """
            관리자가 기존 사용자의 소속·영역·역할·활성 상태를 전체 교체합니다.

            조회한 version을 보내며 마지막 활성 관리자의 비활성화·관리자 역할 회수는 거부합니다.
            같은 설정은 버전을 유지합니다. 변경 요청에는 허용된 Origin이 필요합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "현재 설정과 사용자 버전"),
            @ApiResponse(responseCode = "403", description = "관리자 권한 없음 또는 허용되지 않은 Origin"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 사용자 없음"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 승인 대기·오래된 버전·마지막 활성 관리자 보호")
    })
    public ResponseEntity<UserManagementResponse> updateSettings(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo actor,
            @PathVariable String userId,
            @Valid @RequestBody UpdateUserSettingsRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings.update(actor, userId, request));
    }

}

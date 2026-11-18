package com.team1.portal.domain.user.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.user.dto.*;
import com.team1.portal.domain.user.service.UserManagementService;
import com.team1.portal.domain.user.service.UserRoleGrantService;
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
@RequestMapping("/api/users")
@Tag(name = "사용자 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·필터·버전·역할 조합 오류"),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
        @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE")
})
public class UserAccessController {
    private final UserManagementService management;
    private final UserRoleGrantService grants;

    // 승인 대기는 전체에서 찾고 일반 사용자는 기존 관리 범위로 검색한다.
    @GetMapping
    @Operation(summary = "관리 범위 사용자 목록", description = """
            관리자는 전체, 조직 단위 리더는 기본적으로 실제 자기 소속 조직의 사용자를 검색합니다.
            status=PENDING이면 조직 단위 리더도 소속 미지정을 포함한 전체 승인 대기자를 조회합니다.

            기본 페이지는 0/20이며 생성 시각·ID 최신순으로 반환합니다.
            """)
    @ApiResponse(responseCode = "200", description = "사용자 페이지, 대상이 없으면 빈 목록")
    public ResponseEntity<UserManagementResponse.UserPage> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo actor,
            @Valid @ParameterObject @ModelAttribute UserManagementQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(management.managedList(actor, query));
    }

    // 현재 관리 범위 안의 사용자 설정과 버전을 조회한다.
    @GetMapping("/{userId}")
    @Operation(summary = "관리 범위 사용자 상세", description = """
            관리자는 전체, 조직 단위 리더는 자기 조직 사용자와 전체 승인 대기자의 설정을 조회합니다.

            대기자 조회가 다른 조직으로의 승인·역할 부여 권한을 부여하지는 않습니다.
            """)
    @ApiResponse(responseCode = "200", description = "현재 사용자 설정과 버전")
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 사용자 없음")
    public ResponseEntity<UserManagementResponse> detail(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo actor,
            @PathVariable String userId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(management.managedDetail(actor, userId));
    }

    // 기존 설정을 보존하며 현재 관리 범위에 허용된 역할만 추가한다.
    @PostMapping("/{userId}/roles")
    @Operation(summary = "사용자 역할 추가", description = """
            관리자·조직 단위 리더가 조회한 version과 추가할 roles를 보냅니다. 리더는 자기 조직의 다른 사용자에게 담당자·조직 리더 역할만 부여합니다.
            영역 리더 역할은 관리자만 부여합니다.

            기존 역할·영역·배정은 유지하며 이미 가진 역할만 요청하면 버전도 유지합니다. 허용된 Origin이 필요합니다.
            """)
    @ApiResponse(responseCode = "200", description = "현재 설정과 사용자 버전")
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 사용자 없음")
    @ApiResponse(responseCode = "409", description = "CONFLICT: 승인 대기 또는 오래된 버전")
    public ResponseEntity<UserManagementResponse> grant(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo actor,
            @PathVariable String userId,
            @Valid @RequestBody GrantUserRolesRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(grants.grant(actor, userId, request));
    }
}

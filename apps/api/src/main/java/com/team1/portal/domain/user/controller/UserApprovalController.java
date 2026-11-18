package com.team1.portal.domain.user.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.user.dto.ApproveUserRequest;
import com.team1.portal.domain.user.dto.UserManagementResponse;
import com.team1.portal.domain.user.service.UserApprovalService;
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
@RequestMapping("/api/users/{userId}")
@Tag(name = "사용자 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·버전·조직·영역·역할 조합 오류"),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
        @ApiResponse(responseCode = "403",
                description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED"),
        @ApiResponse(responseCode = "404", description = "NOT_FOUND: 사용자 없음"),
        @ApiResponse(responseCode = "409", description = "CONFLICT: 승인 대기 아님 또는 오래된 사용자 버전")
})
public class UserApprovalController {
    private final UserApprovalService service;

    // 승인 조직 범위 안에서 대상의 최소 정보와 승인에 필요한 버전을 조회한다.
    @GetMapping("/approval-context")
    @Operation(summary = "사용자 승인 정보", description = """
            활성 관리자·조직 단위 리더가 승인할 사용자의 이름·이메일·현재 버전을 조회합니다.

            조직 단위 리더는 orgUnitId로 자기 소속 조직을 지정하며 기존 타 조직 소속 사용자는 조회할 수 없습니다.
            """)
    @ApiResponse(responseCode = "200", description = "승인 대상 정보와 현재 버전")
    public ResponseEntity<UserManagementResponse.ApprovalContext> context(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo actor,
            @PathVariable String userId,
            @RequestParam(required = false) String orgUnitId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.context(actor, userId, orgUnitId));
    }

    // 사용자 승인과 현재 소속·영역·역할을 함께 저장한다.
    @PostMapping("/approval")
    @Operation(summary = "사용자 가입 승인", description = """
            활성 관리자·조직 단위 리더가 승인 대기 사용자에게 조직·영역·역할을 지정하고 활성화합니다.

            조직 단위 리더는 자기 소속 조직의 담당자·조직 리더 역할만 부여하며 영역 리더 역할은 관리자만 부여합니다.
            조회한 version을 보내며 승인 후 같은 요청도 409입니다. 변경 요청에는 허용된 Origin이 필요합니다.
            """)
    @ApiResponse(responseCode = "200", description = "승인 후 사용자 설정과 새 버전")
    public ResponseEntity<UserManagementResponse> approve(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo actor,
            @PathVariable String userId,
            @Valid @RequestBody ApproveUserRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.approve(actor, userId, request));
    }
}

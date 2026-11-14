package com.team1.portal.domain.organization.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.organization.dto.OptionResponse;
import com.team1.portal.domain.organization.service.OptionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Tag(name = "선택 목록")
@ApiResponses({
        @ApiResponse(responseCode = "200", description = "선택 목록. 해당 데이터가 없으면 items=[]",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = OptionResponse.class))),
        @ApiResponse(responseCode = "400", description = "사업 ID 누락·형식 오류 또는 비활성·없는 사업",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class)))
})
@RequestMapping("/api/options")
@RequiredArgsConstructor
@SecurityRequirement(name = "sessionCookie")
public class OptionController {
    private final OptionService service;

    // 승인된 활성 사용자에게 홈·업무 화면의 사업 선택 목록을 반환한다.
    @GetMapping("/businesses")
    @Operation(summary = "사업 선택 목록", description = """
            승인된 활성 사용자가 선택할 활성 사업을 표시 순서·ID 오름차순으로 반환합니다.

            사업 선택은 업무 조회·처리 권한을 부여하지 않습니다. 각 API에서 현재 조직·영역·배정 범위를 검사합니다.
            """)
    public ResponseEntity<OptionResponse> businesses(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.businesses(user));
    }

    // 관리자용 조직 선택 목록 반환
    @GetMapping("/org-units")
    @Operation(summary = "조직 선택 목록", description = """
            관리자가 활성 businessId를 지정하면 신규 과정 등록용 활성·미폐쇄 조직을 sortOrder·ID 오름차순으로 반환합니다.
            조직은 사업별 소속이 아닌 전역 설정입니다.
            """)
    public OptionResponse orgUnits(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "사업 선택 목록에서 확인한 활성 사업 ID", example = "1")
            @RequestParam String businessId
    ) {
        return service.orgUnits(user, businessId);
    }

    // 관리자용 영역 선택 목록 반환
    @GetMapping("/areas")
    @Operation(summary = "영역 선택 목록", description = """
            관리자가 활성 businessId를 지정하면 활성 영역을 sortOrder·ID 오름차순으로 반환합니다.
            응답 ID를 템플릿의 areaId로 사용합니다.
            """)
    public OptionResponse areas(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "사업 선택 목록에서 확인한 활성 사업 ID", example = "1")
            @RequestParam String businessId
    ) {
        return service.areas(user, businessId);
    }
}

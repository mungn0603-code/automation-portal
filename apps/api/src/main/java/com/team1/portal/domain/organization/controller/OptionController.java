package com.team1.portal.domain.organization.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.organization.dto.OptionResponse;
import com.team1.portal.domain.organization.dto.OptionQuery;
import jakarta.validation.Valid;
import org.springdoc.core.annotations.ParameterObject;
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
        @ApiResponse(responseCode = "400", description = "사업 ID·목적·범위 오류 또는 비활성·없는 사업",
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

    // 등록용 또는 현재 조회 범위의 조직 선택 목록을 반환한다.
    @GetMapping("/org-units")
    @Operation(summary = "조직 선택 목록", description = """
            기본값은 관리자 등록용 활성·미폐쇄 조직입니다.

            purpose=read는 선택 사업에서 현재 역할·배정으로 조회 가능한 조직을 반환합니다.
            scope=mine/all이며 조회용 기본값은 all입니다.
            """)
    public ResponseEntity<OptionResponse> orgUnits(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute OptionQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.orgUnits(user, query));
    }

    // 등록용 또는 현재 조회 범위의 영역 선택 목록을 반환한다.
    @GetMapping("/areas")
    @Operation(summary = "영역 선택 목록", description = """
            기본값은 관리자 등록용 활성 영역입니다.

            purpose=read는 선택 사업에서 현재 역할·배정으로 조회 가능한 영역을 반환합니다.
            scope=mine/all이며 조회용 기본값은 all입니다.
            """)
    public ResponseEntity<OptionResponse> areas(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute OptionQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.areas(user, query));
    }

    // 사용자 승인·설정에 필요한 활성 영역 선택 목록을 반환한다.
    @GetMapping("/user-areas")
    @Operation(summary = "사용자 관리용 영역 선택 목록", description = """
            활성 관리자·조직 단위 리더가 사용자 승인·설정에 사용할 활성 영역을 조회합니다.

            조직 단위 리더는 소속 조직이 있어야 합니다. 사업 ID는 필요하지 않으며 과정 등록 여부와 관계없이 반환합니다.
            """)
    public ResponseEntity<OptionResponse> userAreas(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.userAreas(user));
    }
}

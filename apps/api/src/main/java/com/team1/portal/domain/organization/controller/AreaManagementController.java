package com.team1.portal.domain.organization.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.organization.dto.*;
import com.team1.portal.domain.organization.service.AreaManagementService;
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
@RequestMapping("/api/admin/areas")
@Tag(name = "목록 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 입력 형식·상태 오류"),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
        @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태·Origin 오류")
})
public class AreaManagementController {
    private final AreaManagementService service;

    // 관리자에게 숨긴 영역을 포함한 설정과 현재 참조 집계를 제공한다.
    @GetMapping
    @Operation(summary = "영역 관리 목록", description = """
            관리자가 state=all(기본)·active·inactive로 조회합니다. 표시 순서·ID순입니다.

            과정 수·담당/열람 사용자 수·리더 범위를 포함한 사용 여부를 제공합니다.
            """)
    public ResponseEntity<AreaResponse.AreaList> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @RequestParam(defaultValue = "all") String state
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.list(user, state));
    }

    // 관리자 영역 추가와 생성 감사를 연결한다.
    @PostMapping
    @Operation(summary = "영역 추가", description = """
            관리자가 이름·표시 순서·활성·다른 영역 보기 설정을 지정합니다. 내부 코드는 서버가 생성하며 숨긴 영역도 이름을 예약합니다.

            허용된 Origin이 필요합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "새 영역 설정"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 이름 중복")
    })
    public ResponseEntity<AreaResponse> create(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody CreateAreaRequest request
    ) {
        return ResponseEntity.status(201)
                .cacheControl(CacheControl.noStore())
                .body(service.create(user, request));
    }

    // 관리자 이름·순서·숨김 교체 요청에 현재 버전을 적용한다.
    @PutMapping("/{areaId}")
    @Operation(summary = "영역 설정 수정", description = """
            관리자가 현재 version과 이름·표시 순서·활성 여부·allowCrossAreaView를 모두 보냅니다. 허용된 Origin이 필요합니다.

            allowCrossAreaView는 보는 담당자의 지정 영역을 기준으로 배정 과정 내 조회만 확대합니다. 처리 권한은 추가하지 않습니다.

            isActive=false는 등록용·사용자 관리용 선택 목록에서 숨깁니다. 내부 코드·영역 지정·역할·배정·업무 연결은 유지하며 동일 값은 버전·감사를 늘리지 않습니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "저장 후 영역 설정"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 영역"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 이름 중복 또는 오래된 version")
    })
    public ResponseEntity<AreaResponse> update(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String areaId,
            @Valid @RequestBody UpdateAreaRequest request
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.update(user, areaId, request));
    }

    // 참조 없는 영역만 현재 버전으로 삭제한다.
    @DeleteMapping("/{areaId}")
    @Operation(summary = "미사용 영역 삭제", description = """
            관리자가 조회한 version을 보냅니다. 활성·숨김 여부와 무관하게 참조가 없는 영역만 삭제합니다.

            isInUse=true인 영역은 숨김을 사용합니다. 허용된 Origin이 필요합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "삭제된 영역 ID"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 영역"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 사용 중이거나 오래된 version")
    })
    public ResponseEntity<AreaResponse.Deleted> delete(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String areaId,
            @Parameter(description = "목록에서 조회한 현재 영역 버전")
            @RequestParam Long version
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.delete(user, areaId, version));
    }
}

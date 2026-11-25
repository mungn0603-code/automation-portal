package com.team1.portal.domain.integration.controller;

import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.integration.dto.ApiClientListResponse;
import com.team1.portal.domain.integration.dto.IssueApiClientRequest;
import com.team1.portal.domain.integration.dto.IssuedApiClientResponse;
import com.team1.portal.domain.integration.service.ApiClientService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/api-clients")
@Tag(name = "서비스 토큰 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponse(responseCode = "400", description = "입력 형식 또는 사업 지정 오류")
@ApiResponse(responseCode = "401", description = "관리자 세션 필요")
@ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태·Origin 오류")
public class ApiClientController {
    private final ApiClientService service;

    // 발급·폐기 정보를 토큰 원문과 해시 없이 반환한다.
    @GetMapping
    @Operation(summary = "서비스 토큰 목록", description = """
            활성 관리자가 서비스 토큰의 발급 정보와 폐기 시각을 최근 발급 순으로 조회합니다.

            발급 ID로 폐기를 요청할 수 있으며 토큰 원문과 해시는 응답에 포함되지 않습니다.
            """)
    @ApiResponse(responseCode = "200", description = "서비스 토큰 발급·폐기 목록")
    public ResponseEntity<ApiClientListResponse> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) UserInfo user
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(user));
    }

    // 토큰 발급 원문을 캐시하지 않는 응답으로 전달한다.
    @PostMapping
    @Operation(summary = "서비스 토큰 발급", description = """
            관리자가 이름, COURSE_SUMMARY_READ 권한, 허용 사업 ID를 지정합니다.

            토큰 원문은 발급 응답에서 한 번만 확인할 수 있습니다. 허용된 Origin이 필요합니다.
            """)
    @ApiResponse(responseCode = "201", description = "발급 정보와 토큰 원문")
    public ResponseEntity<IssuedApiClientResponse> issue(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) UserInfo user,
            @Valid @RequestBody IssueApiClientRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(service.issue(user, request));
    }

    // 지정한 발급 ID를 폐기하고 응답 본문은 비운다.
    @DeleteMapping("/{id}")
    @Operation(summary = "서비스 토큰 폐기", description = """
            관리자가 발급 ID를 지정합니다. 이미 폐기된 ID도 성공으로 응답합니다.

            허용된 Origin이 필요합니다.
            """)
    @ApiResponse(responseCode = "204", description = "폐기 완료")
    @ApiResponse(responseCode = "404", description = "존재하지 않는 발급 ID")
    public ResponseEntity<Void> revoke(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) UserInfo user,
            @PathVariable String id
    ) {
        service.revoke(user, id);
        return ResponseEntity.noContent().build();
    }
}

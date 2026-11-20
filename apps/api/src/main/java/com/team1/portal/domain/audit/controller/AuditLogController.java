package com.team1.portal.domain.audit.controller;

import com.team1.portal.domain.audit.dto.AuditLogQuery;
import com.team1.portal.domain.audit.dto.AuditLogResponse;
import com.team1.portal.domain.audit.service.AuditLogReadService;
import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "감사 기록")
@SecurityRequirement(name = "sessionCookie")
public class AuditLogController {
    private final AuditLogReadService service;

    // 관리자에게 감사 기록을 최신순으로 제공한다.
    @GetMapping("/api/admin/audit-logs")
    @Operation(summary = "관리자 감사 기록 목록", description = """
            관리자가 관리 변경과 할 일 처리 기록을 행위, 대상 종류·ID, 발생 시각으로 조회합니다.

            최신순으로 기본 20건을 반환합니다. 행위와 식별 정보를 제공하며 변경 원문과 메모는 제외합니다.
            """)
    @ApiResponse(responseCode = "400", description = "필터 값 또는 조합 오류")
    @ApiResponse(responseCode = "401", description = "로그인 필요")
    @ApiResponse(responseCode = "403", description = "관리자 권한 또는 계정 상태 오류")
    public ResponseEntity<AuditLogResponse> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) UserInfo user,
            @Valid @ModelAttribute @ParameterObject AuditLogQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(user, query));
    }
}

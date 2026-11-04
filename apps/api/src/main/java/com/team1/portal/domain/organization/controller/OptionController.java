package com.team1.portal.domain.organization.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.organization.dto.OptionResponse;
import com.team1.portal.domain.organization.service.OptionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/options")
@RequiredArgsConstructor
@SecurityRequirement(name = "sessionCookie")
public class OptionController {
    private final OptionService service;

    // 관리자용 사업 선택 목록 반환
    @GetMapping("/businesses")
    @Operation(summary = "사업 선택 목록 (현재 관리자만 지원)")
    public OptionResponse businesses(
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user
    ) {
        return service.businesses(user);
    }

    // 관리자용 조직 선택 목록 반환
    @GetMapping("/org-units")
    @Operation(summary = "조직 선택 목록 (현재 관리자만 지원)")
    public OptionResponse orgUnits(
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @RequestParam String businessId
    ) {
        return service.orgUnits(user, businessId);
    }

    // 관리자용 영역 선택 목록 반환
    @GetMapping("/areas")
    @Operation(summary = "영역 선택 목록 (현재 관리자만 지원)")
    public OptionResponse areas(
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @RequestParam String businessId
    ) {
        return service.areas(user, businessId);
    }
}

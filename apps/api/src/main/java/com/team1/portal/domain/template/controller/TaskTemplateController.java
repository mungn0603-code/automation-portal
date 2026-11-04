package com.team1.portal.domain.template.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.dto.TemplateResponse;
import com.team1.portal.domain.template.service.TaskTemplateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;

@RestController
@RequestMapping("/api/admin/templates")
@RequiredArgsConstructor
@SecurityRequirement(name = "sessionCookie")
public class TaskTemplateController {
    private final TaskTemplateService service;

    // 세션에서 확인한 현재 사용자로 템플릿 등록
    @PostMapping
    @Operation(summary = "관리자 템플릿 등록")
    public ResponseEntity<TemplateResponse> create(
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody CreateTemplateRequest request
    ) {
        var response = service.create(user, request);
        return ResponseEntity
                .created(URI.create("/api/admin/templates/" + response.template().id()))
                .body(response);
    }

    // 사업별 활성 템플릿 목록 조회
    @GetMapping
    @Operation(summary = "관리자 템플릿 목록")
    public TemplateResponse.TemplatePage list(
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @RequestParam String businessId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return service.list(user, businessId, page, size);
    }

    // 템플릿 상세 조회
    @GetMapping("/{templateId}")
    @Operation(summary = "관리자 템플릿 상세")
    public TemplateResponse detail(
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String templateId
    ) {
        return service.detail(user, templateId);
    }
}

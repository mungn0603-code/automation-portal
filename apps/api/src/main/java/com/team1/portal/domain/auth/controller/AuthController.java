package com.team1.portal.domain.auth.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.dto.TestLoginRequest;
import com.team1.portal.domain.auth.service.TestLoginService;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    public static final String SESSION_USER_ID = "authenticatedUserId";
    private final TestLoginService testLoginService;
    private final List<String> allowedOrigins;

    public AuthController(TestLoginService testLoginService,
                          @Value("${portal.auth.allowed-origins}") List<String> allowedOrigins) {
        this.testLoginService = testLoginService;
        this.allowedOrigins = List.copyOf(allowedOrigins);
    }

    @PostMapping(value = "/test-login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AuthResponse> testLogin(@Valid @RequestBody TestLoginRequest body,
                                                 HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || !allowedOrigins.contains(origin)) {
            throw new BusinessException(ErrorCode.ORIGIN_NOT_ALLOWED);
        }
        var response = testLoginService.login(body);
        // DB 처리 성공 후 기존 세션을 폐기하고 새 ID로 로그인
        var previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        request.getSession(true).setAttribute(SESSION_USER_ID, Long.valueOf(response.user().id()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }
}

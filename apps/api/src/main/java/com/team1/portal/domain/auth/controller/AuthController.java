package com.team1.portal.domain.auth.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.dto.TestLoginRequest;
import com.team1.portal.domain.auth.service.TestLoginService;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "인증", description = "시험 로그인, 세션 기반 현재 사용자 조회 및 로그아웃")
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    public static final String SESSION_USER_ID = "authenticatedUserId";
    private final TestLoginService testLoginService;
    private final List<String> allowedOrigins;
    private final AuthUserService authUserService;
    private final boolean secureCookie;

    public AuthController(TestLoginService testLoginService, AuthUserService authUserService,
                          @Value("${portal.auth.allowed-origins}") List<String> allowedOrigins,
                          @Value("${server.servlet.session.cookie.secure:false}") boolean secureCookie) {
        this.testLoginService = testLoginService;
        this.authUserService = authUserService;
        this.secureCookie = secureCookie;
        this.allowedOrigins = List.copyOf(allowedOrigins);
    }

    // 시험 인증·사용자 처리 성공 후 새 로그인 세션 발급
    @Operation(summary = "시험 로그인", description = """
            AUTH_MODE=test에서 이메일과 공통 시험 비밀번호로 로그인한다.

            신규 이메일은 이름을 입력해야 하며, 조직·역할 없는 승인 대기 계정을 생성한다.

            기존 계정은 이름을 생략할 수 있고, 입력해도 저장된 이름을 변경하지 않는다.

            성공 시 새 JSESSIONID 세션 쿠키를 발급하며 ACTIVE 또는 PENDING 상태를 반환한다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "로그인 성공. user.status로 활성·승인 대기 구분",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = AuthResponse.class))),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 입력 형식 오류 또는 신규 이름 누락",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "INVALID_CREDENTIALS: 시험 비밀번호 불일치",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "ACCOUNT_INACTIVE: 비활성 계정 / ORIGIN_NOT_ALLOWED: 요청 출처 누락·불일치",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "TEST_LOGIN_DISABLED: 시험 로그인 모드 비활성",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "415", description = "JSON이 아닌 요청 형식",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping(value = "/test-login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AuthResponse> testLogin(@Valid @RequestBody TestLoginRequest body,
                                                 HttpServletRequest request) {
        requireAllowedOrigin(request);
        var response = testLoginService.login(body);
        // DB 처리 성공 후 기존 세션을 폐기하고 새 ID로 로그인
        var previous = request.getSession(false);
        if (previous != null) previous.invalidate();
        request.getSession(true).setAttribute(SESSION_USER_ID, Long.valueOf(response.user().id()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    // 세션의 사용자 ID로 현재 상태·조직·영역·역할 조회
    @Operation(summary = "현재 로그인 사용자 조회", description = """
            세션 쿠키로 사용자를 식별하고 현재 DB의 상태·조직·영역·역할을 반환한다.

            승인 대기도 조회할 수 있으며, 승인·역할 변경은 재로그인 없이 반영된다.

            로그인 후 Swagger에서 호출하면 브라우저가 세션 쿠키를 자동 전송한다.

            삭제·비활성 계정은 세션을 무효화한다.
            """)
    @SecurityRequirement(name = "sessionCookie")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "현재 사용자 정보. 승인 대기는 PENDING 및 빈 영역·역할 목록",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = AuthResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료 또는 삭제된 사용자",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "ACCOUNT_INACTIVE: 로그인 후 비활성화된 계정",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class)))
    })
    @GetMapping("/me")
    public ResponseEntity<AuthResponse> me(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null) throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        if (!(session.getAttribute(SESSION_USER_ID) instanceof Long userId)) {
            session.invalidate();
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(authUserService.currentUser(userId));
        } catch (BusinessException error) {
            // 삭제·비활성 전환은 기존 세션도 무효화. 일시적인 DB 오류와 구분
            if (error.getErrorCode() == ErrorCode.UNAUTHENTICATED
                    || error.getErrorCode() == ErrorCode.ACCOUNT_INACTIVE) {
                session.invalidate();
            }
            throw error;
        }
    }

    // 로그인 세션 무효화 및 세션 쿠키 만료
    @Operation(summary = "로그아웃", description = """
            서버 세션을 무효화하고 JSESSIONID 쿠키를 만료시킨다. 요청 본문은 없다.

            세션이 없거나 이미 로그아웃한 경우도 204를 반환한다.

            허용된 Origin이 필요하며, 204 응답에는 JSON 본문이 없다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "로그아웃 완료 또는 기존 세션 없음", content = @Content),
            @ApiResponse(responseCode = "403", description = "ORIGIN_NOT_ALLOWED: 요청 출처 누락·불일치",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        requireAllowedOrigin(request);
        var session = request.getSession(false);
        if (session != null) session.invalidate();
        // 발급 시와 같은 이름·Path·호스트 범위로 만료 쿠키 전달
        String expiredCookie = ResponseCookie.from("JSESSIONID", "")
                .path("/").httpOnly(true).secure(secureCookie).sameSite("Lax").maxAge(0).build().toString();
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, expiredCookie).build();
    }

    // 로그인·로그아웃 요청의 Origin이 허용 목록에 있는지 확인
    private void requireAllowedOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || !allowedOrigins.contains(origin)) {
            throw new BusinessException(ErrorCode.ORIGIN_NOT_ALLOWED);
        }
    }

}

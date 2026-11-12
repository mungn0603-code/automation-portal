package com.team1.portal.domain.auth.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.dto.TestLoginRequest;
import com.team1.portal.domain.auth.service.TestLoginService;
import com.team1.portal.domain.auth.session.AuthSession;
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
    private final TestLoginService testLoginService;
    private final List<String> allowedOrigins;
    private final AuthSession authSession;
    private final boolean secureCookie;

    public AuthController(TestLoginService testLoginService, AuthSession authSession,
                          @Value("${portal.auth.allowed-origins}") List<String> allowedOrigins,
                          @Value("${server.servlet.session.cookie.secure:false}") boolean secureCookie) {
        this.testLoginService = testLoginService;
        this.authSession = authSession;
        this.secureCookie = secureCookie;
        this.allowedOrigins = List.copyOf(allowedOrigins);
    }

    // 시험 인증·사용자 처리 성공 후 새 로그인 세션 발급
    @Operation(summary = "시험 로그인", description = """
            AUTH_MODE=test에서 이메일·공통 시험 비밀번호로 로그인합니다. 신규 이메일은 이름이 필수이며 조직·역할 없는 PENDING 계정을 생성합니다.
            기존 계정은 이름을 생략할 수 있으며 전달해도 변경하지 않습니다. 성공 시 새 JSESSIONID를 발급합니다.

            세션은 유휴 4시간 또는 로그인 후 최대 12시간 중 먼저 도달한 시점에 만료됩니다. 요청을 계속해도 최대 수명은 연장되지 않습니다.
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
        authSession.start(request, Long.valueOf(response.user().id()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    // 세션의 사용자 ID로 현재 상태·조직·영역·역할 조회
    @Operation(summary = "현재 로그인 사용자 조회", description = """
            세션 쿠키로 현재 DB의 상태·조직·영역·역할을 조회합니다. PENDING도 조회할 수 있고 승인·역할 변경은 재로그인 없이 반영됩니다.
            roles[].area는 리더 지정 영역, user.areas는 담당·열람 영역이며 allowCrossAreaView는 담당 과정 안의 타 영역 열람 설정입니다.

            정상 조회는 유휴 4시간을 갱신하지만 로그인 후 최대 12시간은 유지합니다. 만료 시 세션을 무효화하고 401을 반환합니다.
            삭제·비활성 계정도 세션을 무효화합니다.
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
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(authSession.currentUser(request));
    }

    // 로그인 세션 무효화 및 세션 쿠키 만료
    @Operation(summary = "로그아웃", description = """
            서버 세션과 JSESSIONID 쿠키를 만료시킵니다. 허용된 Origin이 필요하며 요청·응답 본문은 없습니다.
            세션이 없어도 204를 반환합니다.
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

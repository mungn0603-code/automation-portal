package com.team1.portal.domain.document.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.document.dto.DocumentSearchRequest;
import com.team1.portal.domain.document.dto.DocumentSearchResponse;
import com.team1.portal.domain.document.service.DocumentSearchService;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "문서 관리")
@SecurityRequirement(name = "sessionCookie")
public class DocumentSearchController {
    private final DocumentSearchService service;

    // 선택 사업에서 열람 가능한 PDF 본문 구절을 검색한다.
    @PostMapping("/api/documents/search")
    @Operation(summary = "문서 본문 구절 검색", description = """
            활성 사용자가 선택 사업에 공개된 색인 완료 PDF에서 검색어와 유사한 구절을 찾습니다.

            구절과 PDF 쪽 번호를 반환합니다. 검색어는 공백이 아닌 1~500자입니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "검색 구절, 다음 구절 여부, 색인 누락 문서 ID"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 사업 ID·검색어·페이지 입력 오류"),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음 또는 만료"),
            @ApiResponse(responseCode = "403", description = "APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 활성 사업 없음"),
            @ApiResponse(responseCode = "502", description = "NLP_BAD_RESPONSE: NLP 응답 오류"),
            @ApiResponse(responseCode = "503", description = "NLP_UNAVAILABLE: NLP 연결 실패 또는 일시 사용 불가"),
            @ApiResponse(responseCode = "504", description = "NLP_TIMEOUT: NLP 응답 시간 초과")
    })
    public ResponseEntity<DocumentSearchResponse> search(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody DocumentSearchRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.search(user, request));
    }
}

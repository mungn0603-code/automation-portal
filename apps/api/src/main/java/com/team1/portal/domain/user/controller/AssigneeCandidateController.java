package com.team1.portal.domain.user.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.user.dto.AssigneeCandidateQuery;
import com.team1.portal.domain.user.dto.AssigneeCandidateResponse;
import com.team1.portal.domain.user.service.AssigneeCandidateService;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/assignee-candidates")
@RequiredArgsConstructor
@SecurityRequirement(name = "sessionCookie")
@Tag(name = "선택 목록")
public class AssigneeCandidateController {
    private final AssigneeCandidateService service;

    // 관리자 과정 등록용 담당 배정 후보 검색
    @GetMapping
    @Operation(summary = "담당 배정 후보 목록", description = """
            같은 조직·영역의 ACTIVE 사용자 중 ASSIGNEE 역할과 영역 배정이 있는 후보만 반환합니다.

            이름·이메일 부분 검색과 페이지 조회를 지원하며 name·id 오름차순입니다.

            현재는 관리자 신규 과정 등록용만 지원합니다. 리더·기존 과정 재배정은 후속 구현입니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "후보 페이지. 후보가 없으면 items=[]",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = AssigneeCandidateResponse.class))),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 필수 ID·페이지·검색어·미지원 courseId 오류",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class)))
    })
    public AssigneeCandidateResponse list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @ParameterObject @Valid @ModelAttribute AssigneeCandidateQuery query
    ) {
        return service.list(user, query);
    }
}

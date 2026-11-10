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

    // 과정 등록·배정 변경용 담당 후보 검색
    @GetMapping
    @Operation(summary = "담당 배정 후보 목록", description = """
            같은 조직·영역의 ACTIVE ASSIGNEE 중 사용자 영역 연결이 있는 후보를 이름·이메일 부분 검색하고 name·id 오름차순으로 반환합니다.
            courseId 생략은 관리자 신규 등록용이며 전달 시 과정의 사업·조직과 요청 조건이 일치해야 합니다.

            기존 과정은 관리자 또는 전체 배정 조회가 허용되는 리더만 조회합니다. 리더는 미종료 과정의 처리 영역에 INACTIVE 배정이 있어야 합니다.
            관리자는 종료 과정 예외용 후보도 조회할 수 있으며 보관 과정은 거부합니다. 실제 변경 권한·후보는 저장 시 다시 검사합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "후보 페이지. 후보가 없으면 items=[]",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = AssigneeCandidateResponse.class))),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 필수 ID·페이지·검색어·과정 조건 불일치",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 과정 없음",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 보관 과정·리더의 종료 과정 조회",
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

package com.team1.portal.domain.home.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.home.dto.LeaderHomeQuery;
import com.team1.portal.domain.home.dto.LeaderHomeResponse;
import com.team1.portal.domain.home.service.LeaderHomeService;
import com.team1.portal.domain.home.dto.AssigneeHomeQuery;
import com.team1.portal.domain.home.dto.AssigneeHomeResponse;
import com.team1.portal.domain.home.service.AssigneeHomeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/home")
@Tag(name = "홈")
@SecurityRequirement(name = "sessionCookie")
public class HomeController {
    private final AssigneeHomeService service;
    private final LeaderHomeService leaderService;

    // 담당자 홈의 내 알림·달력·과정 진행률을 현재 조회 권한으로 반환한다.
    @GetMapping("/assignee")
    @Operation(summary = "담당자 홈 집계", description = """
            선택 사업의 내 배정 과정에서 요약·알림·달력·선택일 미완료 건수와 과정 진행률을 조회합니다.

            scope=all도 기존 할 일 조회 권한 안에서만 집계합니다. 과정 필터·정렬은 과정 목록에만 적용합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "홈 집계, 배정 과정이 없으면 빈 목록과 0건"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·날짜·범위·페이지 오류"),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
            @ApiResponse(responseCode = "403", description = "APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ACCESS_DENIED"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 활성 사업 없음")
    })
    public ResponseEntity<AssigneeHomeResponse> assignee(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute AssigneeHomeQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(user, query));
    }

    // 리더 열람 알림과 실제 확인 가능한 대기 목록을 반환한다.
    @GetMapping("/leader")
    @Operation(summary = "리더 홈 집계", description = """
            관리자·리더가 선택 사업의 요약·알림·확인 대기·과정별 진행률과 현재 완료 기록을 조회합니다.

            확인 대기는 실제 확인 권한이 있는 업무만 포함합니다. 각 목록은 독립적으로 페이지 조회합니다.
            과정 필터·정렬은 과정 목록에만 적용합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "알림·확인 대기 집계, 대상이 없으면 빈 목록과 0건"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·페이지 오류"),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
            @ApiResponse(responseCode = "403", description = "APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ACCESS_DENIED"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 활성 사업 없음")
    })
    public ResponseEntity<LeaderHomeResponse> leader(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute LeaderHomeQuery query
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(leaderService.get(user, query));
    }

}

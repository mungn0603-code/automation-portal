package com.team1.portal.domain.calendar.controller;

import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.calendar.dto.CreateHolidayRequest;
import com.team1.portal.domain.calendar.dto.HolidayQuery;
import com.team1.portal.domain.calendar.dto.HolidayResponse;
import com.team1.portal.domain.calendar.service.HolidayManagementService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "공휴일·회사 휴무")
@SecurityRequirement(name = "sessionCookie")
public class HolidayController {
    private final HolidayManagementService service;

    // 활성 사용자에게 공휴일과 회사 휴무일을 기간별로 제공한다.
    @GetMapping("/api/holidays")
    @Operation(summary = "공휴일·회사 휴무 목록", description = """
            활성 사용자가 from과 to를 날짜로 지정합니다. 두 날짜를 포함해 조회합니다.

            같은 날의 공휴일과 회사 휴무는 별도 항목으로 표시합니다.
            """)
    public ResponseEntity<HolidayResponse.Page> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) UserInfo user,
            @Valid @ModelAttribute @ParameterObject HolidayQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.list(user, query));
    }

    // 관리자의 회사 휴무를 등록한다.
    @PostMapping("/api/admin/holidays")
    @Operation(summary = "회사 휴무 등록", description = """
            관리자가 날짜와 이름을 지정하면 회사 휴무가 등록됩니다. 허용된 Origin이 필요합니다.

            같은 날짜의 회사 휴무가 이미 있으면 409입니다.
            """)
    @ApiResponse(responseCode = "201", description = "등록 완료")
    @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태·Origin 오류")
    @ApiResponse(responseCode = "409", description = "같은 날짜의 회사 휴무가 이미 있음")
    public ResponseEntity<HolidayResponse.Created> create(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) UserInfo user,
            @Valid @RequestBody CreateHolidayRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(service.create(user, request));
    }
}

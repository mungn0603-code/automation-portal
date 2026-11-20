package com.team1.portal.domain.integration.controller;

import com.team1.portal.domain.integration.dto.CourseSummaryResponse;
import com.team1.portal.domain.integration.interceptor.IntegrationAuthenticationInterceptor;
import com.team1.portal.domain.integration.service.CourseSummaryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/integration/courses")
@Tag(name = "과정별 할 일 요약")
@SecurityRequirement(name = "integrationBearer")
@ApiResponse(responseCode = "401", description = "유효한 서비스 토큰 필요")
public class CourseSummaryController {
    private final CourseSummaryService service;

    // 허용 사업 안의 과정 한 건을 외부 키로 조회한다.
    @GetMapping("/{externalKey}/summary")
    @Operation(summary = "과정 하나의 할 일 요약", description = "토큰에 허용된 활성 사업의 미보관 과정을 외부 키로 조회합니다.")
    @ApiResponse(responseCode = "404", description = "과정 없음 또는 토큰 범위 밖")
    public CourseSummaryResponse get(
            @Parameter(hidden = true)
            @RequestAttribute(IntegrationAuthenticationInterceptor.CLIENT_ID) long clientId,
            @PathVariable String externalKey
    ) {
        return service.get(clientId, externalKey);
    }

    // 허용 사업의 과정을 시작일 필터와 페이지 단위로 조회한다.
    @GetMapping("/summary")
    @Operation(summary = "여러 과정의 할 일 요약 목록", description = """
            토큰에 허용된 사업의 미보관 과정 요약을 시작일·외부 키 순으로 조회합니다.

            from은 과정 시작일 하한을 포함하며, 기본 페이지는 0/20이고 최대 크기는 100입니다.
            """)
    @ApiResponse(responseCode = "400", description = "사업 ID·시작일·페이지 입력 오류")
    @ApiResponse(responseCode = "403", description = "토큰 범위 밖 사업")
    public CourseSummaryResponse.Page list(
            @Parameter(hidden = true)
            @RequestAttribute(IntegrationAuthenticationInterceptor.CLIENT_ID) long clientId,
            @RequestParam(required = false) Long business,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return service.list(clientId, business, from, page, size);
    }
}

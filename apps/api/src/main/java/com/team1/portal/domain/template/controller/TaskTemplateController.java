package com.team1.portal.domain.template.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.dto.TemplateResponse;
import com.team1.portal.domain.template.dto.UpdateTemplateRequest;
import com.team1.portal.domain.template.service.TaskTemplateService;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;

@RestController
@Tag(name = "템플릿")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 입력값·오프셋 조합·페이지 오류",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class)))
})
@RequestMapping("/api/admin/templates")
@RequiredArgsConstructor
@SecurityRequirement(name = "sessionCookie")
public class TaskTemplateController {
    private final TaskTemplateService service;

    // 세션에서 확인한 현재 사용자로 템플릿 등록
    @PostMapping
    @Operation(summary = "템플릿 등록", description = """
            관리자가 활성 사업·영역에 템플릿을 등록합니다. 날짜 기준은 기본 오프셋 또는 장단기 오프셋을 모두 지정합니다.
            ALWAYS는 오프셋 없이 requiresReview=false입니다.

            태그 연결은 아직 지원하지 않으며 문서는 같은 사업에 공개된 항목을 선택합니다.

            등록만으로 기존 과정의 할 일을 생성하지 않습니다.
            """, requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(
                    mediaType = "application/json",
                    schema = @Schema(implementation = CreateTemplateRequest.class),
                    examples = {
                            @ExampleObject(name = "시작일 기준 업무", value = """
                                    {
                                      "businessId": "1",
                                      "areaId": "1",
                                      "templateKey": "T1-TEST-001",
                                      "title": "준비 서류 확인",
                                      "referenceType": "COURSE_START",
                                      "defaultOffsetDays": -7,
                                      "requiresReview": true,
                                      "sortOrder": 0
                                    }
                                    """),
                            @ExampleObject(name = "상시 업무", value = """
                                    {
                                      "businessId": "1",
                                      "areaId": "1",
                                      "templateKey": "T1-ALWAYS-001",
                                      "title": "문의함 확인",
                                      "referenceType": "ALWAYS",
                                      "requiresReview": false,
                                      "sortOrder": 1
                                    }
                                    """)
                    }
            )
    ))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "등록 완료. Location 헤더에 상세 경로 반환",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = TemplateResponse.class)),
                    headers = @Header(
                            name = "Location", description = "생성된 템플릿 상세 경로",
                            schema = @Schema(type = "string", example = "/api/admin/templates/11"))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 같은 사업 안의 템플릿 키 중복",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<TemplateResponse> create(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody CreateTemplateRequest request
    ) {
        var response = service.create(user, request);
        return ResponseEntity
                .created(URI.create("/api/admin/templates/" + response.template().id()))
                .body(response);
    }

    // 관리자 수정 결과와 기존 과정의 업무 반영 건수를 함께 반환
    @PatchMapping("/{templateId}")
    @Operation(summary = "템플릿 수정", description = """
            관리자가 현재 version과 변경할 필드를 보냅니다. 생략은 유지하며 선택 필드의 null은 값을 제거합니다.

            기존 미완료에도 반영하고 완료 기록·상시 메모는 보존합니다. 실패하면 전체 변경을 취소합니다.
            기준 종류 변경은 아직 지원하지 않습니다. 허용된 Origin이 필요합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "변경 후 설정과 업무 반영 결과"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 템플릿 없음"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 오래된 버전 또는 기준 종류 변경")
    })
    public TemplateResponse.Updated update(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String templateId,
            @Valid @RequestBody UpdateTemplateRequest request
    ) {
        return service.update(user, templateId, request);
    }

    // 사업별 활성·비활성 템플릿 목록 조회
    @GetMapping
    @Operation(summary = "템플릿 목록", description = """
            관리자가 businessId의 템플릿을 sortOrder·ID 오름차순으로 조회합니다.
            state는 active(기본)·inactive·all입니다.
            page는 0부터, size는 1~100입니다.
            """)
    @ApiResponse(responseCode = "200", description = "목록 조회 완료. 데이터가 없으면 items=[]",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = TemplateResponse.TemplatePage.class)))
    public TemplateResponse.TemplatePage list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "조회할 사업 ID. 사업 선택 목록에서 확인", example = "1")
            @RequestParam String businessId,
            @Parameter(description = "활성 상태", schema = @Schema(allowableValues = {"active", "inactive", "all"}))
            @RequestParam(defaultValue = "active") String state,
            @Parameter(description = "0부터 시작하는 페이지 번호. 조회 가능한 페이지 범위를 초과하면 400을 반환합니다.", schema = @Schema(minimum = "0"))
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "페이지당 항목 수", schema = @Schema(minimum = "1", maximum = "100"))
            @RequestParam(defaultValue = "20") int size
    ) {
        return service.list(user, businessId, state, page, size);
    }

    // 템플릿 상세 조회
    @GetMapping("/{templateId}")
    @Operation(summary = "템플릿 상세", description = "활성·비활성 템플릿의 설정과 현재 버전을 조회합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "상세 조회 완료",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = TemplateResponse.class))),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 템플릿 없음",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ErrorResponse.class)))
    })
    public TemplateResponse detail(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "등록 응답 또는 목록에서 확인한 템플릿 ID", example = "11")
            @PathVariable String templateId
    ) {
        return service.detail(user, templateId);
    }
}

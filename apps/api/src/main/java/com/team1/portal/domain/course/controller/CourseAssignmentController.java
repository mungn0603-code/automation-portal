package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.course.dto.CourseAssignmentResponse;
import com.team1.portal.domain.course.service.CourseAssignmentService;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/courses")
@RequiredArgsConstructor
@Tag(name = "과정 담당 배정")
@SecurityRequirement(name = "sessionCookie")
public class CourseAssignmentController {
    private final CourseAssignmentService service;

    // 전체 배정 조회가 허용되는 관리자·리더의 변경용 정보 조회
    @GetMapping("/{courseId}/assignment-context")
    @Operation(summary = "과정 배정 변경 정보", description = """
            관리자 또는 전체 배정을 조회할 수 있고 해당 과정의 처리 범위를 가진 리더만 조회합니다.
            일부 영역만 조회할 수 있는 리더·담당자·열람 전용 역할만으로는 전체 배정을 공개하지 않습니다.

            과정 version과 현재 담당자의 ID·이름·상태를 반환하며 비활성 담당자도 유지합니다.
            전체 조회 권한과 리더의 실제 처리 영역은 구분합니다.

            종료 과정은 조회할 수 있지만 일반 교체 권한은 false이며 관리자 예외 범위를 별도로 표시합니다.
            보관 과정은 409입니다. permissions는 현재 역할·배정·날짜 기준이며 실제 후보·추가·삭제 검사는 별도입니다.

            현재는 조회만 제공하며 실제 배정 교체·기존 과정 후보 연동은 후속 구현입니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "배정 변경용 최소 과정·현재 배정·권한 조회 완료"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 잘못된 과정 ID",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 과정",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 보관 과정",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 조회 실패",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public CourseAssignmentResponse context(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId
    ) {
        return service.context(user, courseId);
    }
}

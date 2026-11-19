package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.course.dto.CourseHistoryResponse;
import com.team1.portal.domain.course.service.CourseHistoryService;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@Tag(name = "과정")
@SecurityRequirement(name = "sessionCookie")
public class CourseHistoryController {
    private final CourseHistoryService service;

    // 관리자에게 과정 정보·배정·일정·CSV 변경 이력과 마지막 수정 정보를 제공한다.
    @GetMapping("/api/admin/courses/{courseId}/changes")
    @Operation(summary = "과정 통합 변경 이력", description = """
            활성 관리자가 보관 과정을 포함한 정보·담당 배정·일정·CSV·보관·복원 변경을 시각·이력 ID 내림차순으로 조회합니다.

            마지막 수정자·시각은 페이지와 무관한 최신 변경 기준이며 변경 이력이 없으면 null입니다.
            일반 변경의 사유는 null이며 관리자 예외 변경은 저장된 사유를 반환합니다. page는 0부터, size는 1~100입니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "최신 수정 정보와 변경 이력 페이지"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·페이지 입력 오류",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료"),
            @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태 오류"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 과정·실제 삭제된 과정")
    })
    public ResponseEntity<CourseHistoryResponse> changes(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.changes(user, courseId, page, size));
    }
}

package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.course.dto.CourseDeletionResponse;
import com.team1.portal.domain.course.service.CourseLifecycleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/courses")
@Tag(name = "과정")
@SecurityRequirement(name = "sessionCookie")
public class CourseLifecycleController {
    private final CourseLifecycleService service;

    // 관리자 요청의 버전과 실제 삭제·보관 결과를 연결한다.
    @DeleteMapping("/{courseId}")
    @Operation(summary = "과정 삭제·보관", description = """
            관리자가 조회한 과정 version을 보냅니다. 처리·취소 또는 상시 메모 이력이 있으면 보관하고, 없으면 실제 삭제합니다.

            보관 과정은 일반 목록·홈에서 제외되며 업무·배정·일정 변경을 할 수 없습니다. 허용된 Origin이 필요합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "DELETED 또는 ARCHIVED 처리 결과"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·version 오류"),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
            @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태·Origin 오류"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 과정"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 오래된 version 또는 이미 보관된 과정")
    })
    public ResponseEntity<CourseDeletionResponse> delete(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId,
            @Parameter(description = "마지막으로 조회한 과정 버전", schema = @Schema(minimum = "0"))
            @RequestParam Long version
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.delete(user, courseId, version));
    }
}

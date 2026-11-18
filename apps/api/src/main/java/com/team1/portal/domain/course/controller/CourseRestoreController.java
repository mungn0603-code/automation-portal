package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.course.dto.CourseRestorationResponse;
import com.team1.portal.domain.course.dto.RestoreCourseRequest;
import com.team1.portal.domain.course.service.CourseRestoreService;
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
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/courses")
@Tag(name = "과정")
@SecurityRequirement(name = "sessionCookie")
public class CourseRestoreController {
    private final CourseRestoreService service;

    // 관리자 복원 요청의 현재 버전과 보관 해제·재계산 결과를 연결한다.
    @PostMapping("/{courseId}/restore")
    @Operation(summary = "보관 과정 복원", description = """
            관리자가 보관 과정 상세의 version을 보냅니다. 활성 사업·조직의 보관 과정만 복원하며 허용된 Origin이 필요합니다.

            현재 템플릿·휴일 규칙을 미완료에 적용하고 완료 이력·상시 메모는 보존합니다. 종료 과정의 정보 수정 제한은 유지합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "복원 후 과정과 재계산 결과"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·version·지원하지 않는 필드"),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
            @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태·Origin 오류"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없거나 실제 삭제된 과정"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 미보관·오래된 version·비활성 사업/조직")
    })
    public ResponseEntity<CourseRestorationResponse> restore(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId,
            @Valid @RequestBody RestoreCourseRequest request
    ) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.restore(user, courseId, request));
    }
}

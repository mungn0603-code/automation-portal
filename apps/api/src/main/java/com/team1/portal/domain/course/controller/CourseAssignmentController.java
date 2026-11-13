package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.course.dto.CourseAssignmentResponse;
import com.team1.portal.domain.course.dto.ReplaceCourseAssigneesRequest;
import com.team1.portal.domain.course.dto.ReplaceEndedCourseAssigneesRequest;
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
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
@Tag(name = "과정 담당 배정")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·중복·배정 후보·입력 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 과정",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "409", description = "CONFLICT: 보관·종료 상태 또는 오래된 과정 version",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 처리 실패. 변경은 전체 롤백",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class CourseAssignmentController {
    private final CourseAssignmentService service;

    // 전체 배정 조회가 허용되는 관리자·리더의 변경용 정보 조회
    @GetMapping("/courses/{courseId}/assignment-context")
    @Operation(summary = "과정 배정 변경 정보", description = """
            관리자 또는 과정 전체 배정을 조회할 수 있는 처리 범위의 리더에게 과정 version·현재 배정·permissions를 반환합니다.
            조직명·영역명과 현재 담당자의 이름·이메일·상태를 제공하며 비활성 담당자·영역의 기존 배정도 포함합니다.
            일부 영역만 조회 가능한 사용자에게는 공개하지 않습니다.

            종료 과정의 일반 교체는 불가하고 관리자 예외 여부는 canReplaceEndedAssignments로 표시합니다. 보관 과정은 409입니다.
            후보 조회에는 courseId를 전달하며 실제 변경 권한·후보 검사는 저장 시 수행합니다.
            """)
    @ApiResponse(responseCode = "200", description = "배정 변경용 최소 과정·현재 배정·권한")
    public CourseAssignmentResponse context(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId
    ) {
        return service.context(user, courseId);
    }

    // 전체 목록을 교체하되 유지되는 행과 완료 기록은 바꾸지 않음
    @PutMapping("/admin/courses/{courseId}/assignees")
    @Operation(summary = "과정 전체 담당 배정 교체", description = """
            assignment-context의 course.version과 전체 assignees를 보냅니다. 생략 영역·빈 userIds는 해제, assignees=[]는 전체 해제입니다.
            중복 영역·사용자와 부적격 신규 후보는 400입니다. 새 후보는 같은 조직·활성 영역의 ACTIVE ASSIGNEE이며 기존 비활성 배정은 유지할 수 있습니다.

            관리자는 전체 영역을, 전체 배정 조회가 가능한 리더는 처리 범위의 비활성 담당자만 교체합니다.
            리더는 정상 담당자·권한 밖 배정을 삭제할 수 없고 교체 영역에 정상 후보가 한 명 이상 남아야 합니다.

            종료·보관 과정, 오래된 version은 409입니다. 최신 배정·권한 조회 후 사용자 확인을 거쳐 다시 저장합니다.
            실제 변경만 과정 version·감사를 갱신하며 동일 배정은 200과 변경 건수 0입니다. 일정·업무 상태·마감·과거 처리자는 유지합니다.
            영향 건수는 변경 영역의 기존 비대체 TODO 수이며 실패 시 전체 롤백합니다.
            """)
    @ApiResponse(responseCode = "200", description = "교체 후 과정 버전·현재 배정·권한·실제 변경 영역/업무 수")
    public CourseAssignmentResponse.Updated replace(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId,
            @Valid @RequestBody ReplaceCourseAssigneesRequest request
    ) {
        return service.replace(user, courseId, request);
    }

    // 관리자만 종료 과정의 배정을 필수 사유와 함께 교체
    @PutMapping("/admin/courses/{courseId}/ended-assignees")
    @Operation(summary = "종료 과정 관리자 배정 교체", description = """
            관리자가 종료된 과정에 assignment-context의 course.version·전체 assignees·trim 후 1~1000자 reason을 보냅니다.
            미종료·보관 과정, 동일 배정, 오래된 version은 409입니다. 최신 상태 확인 없이 version만 바꿔 재시도하지 않습니다.

            후보·중복 검사는 일반 교체와 같으며 변경 전후·처리자·사유를 함께 저장합니다.
            종료일·업무 마감·완료 이력은 유지하고 변경 영역의 기존 비대체 TODO 수를 반환합니다.
            """)
    @ApiResponse(responseCode = "200", description = "종료 과정 배정 교체 결과")
    public CourseAssignmentResponse.Updated replaceEnded(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId,
            @Valid @RequestBody ReplaceEndedCourseAssigneesRequest request
    ) {
        return service.replaceEnded(user, courseId, request);
    }
}

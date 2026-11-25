package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.course.dto.CorrectCourseEndDateRequest;
import com.team1.portal.domain.course.dto.CourseScheduleResponse;
import com.team1.portal.domain.course.dto.UpdateCourseScheduleRequest;
import com.team1.portal.domain.course.service.CourseScheduleService;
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
@Tag(name = "과정 일정")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 날짜·필드·페이지 입력 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 과정",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "409", description = "CONFLICT: 보관·종료·오래된 버전",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 변경·재계산·이력 저장 실패, 전체 롤백",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class CourseScheduleController {
    private final CourseScheduleService service;

    // 일정 변경 역할·범위를 충족하는 사용자의 최소 일정과 현재 권한 조회
    @GetMapping("/courses/{courseId}/schedule-context")
    @Operation(summary = "과정 일정 수정 정보", description = """
            관리자·해당 조직의 조직 단위 리더·현재 배정된 ASSIGNEE에게 일정·과정 version·수정 권한을 반환합니다.
            영역 리더·열람 전용 역할만으로는 조회할 수 없습니다. 폐쇄 조직은 담당자 조회가 불가합니다.

            보관 과정은 관리자만 읽기 전용으로 조회할 수 있습니다.

            종료 과정도 조회할 수 있으나 일반 수정은 불가합니다. 관리자 정정 가능 여부는 canCorrectEndDate를 사용합니다.
            """)
    public CourseScheduleResponse context(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId
    ) {
        return service.context(user, courseId);
    }

    // 일반 일정 변경과 미완료 재계산·감사 이력을 같은 트랜잭션으로 저장
    @PatchMapping("/courses/{courseId}/schedule")
    @Operation(summary = "과정 시작일·종료일 변경", description = """
            schedule-context의 course.version과 startDate·endDate 중 하나 이상을 보냅니다. 생략은 유지, null·다른 변경 필드는 400입니다.
            조회와 같은 역할·범위를 적용하며 저장된 종료일이 KST 오늘보다 이전이면 409입니다. 종료일 당일에는 과거 날짜로 정정할 수 있습니다.

            실제 변경만 version·scheduleRevision을 증가시키고 미완료 업무를 재계산합니다. 완료 기록·상시 메모는 보존합니다.
            동일 값은 200과 재계산 건수 0이며 상태·권한·version 검사는 유지합니다. 저장 실패 시 전체 롤백합니다.

            409이면 최신 일정·권한을 조회하고 사용자 확인 후 요청을 재구성합니다. version만 바꿔 자동 재시도하지 않습니다.
            """)
    public CourseScheduleResponse.Updated update(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId,
            @Valid @RequestBody UpdateCourseScheduleRequest request
    ) {
        return service.update(user, courseId, request);
    }

    // 관리자 사유 필수 예외로 이미 종료된 과정의 종료일만 정정
    @PostMapping("/admin/courses/{courseId}/end-date-corrections")
    @Operation(summary = "종료 과정 종료일 정정", description = """
            관리자가 종료된 과정에 schedule-context의 course.version·새 endDate·trim 후 1~1000자 reason을 보냅니다.
            새 종료일은 기존 시작일 이상이어야 하며 과거·오늘·미래를 허용합니다. 시작일은 변경하지 않습니다.

            미종료·보관 과정, 동일 종료일, 오래된 version은 409입니다. 충돌 시 최신 상태를 확인하며 자동 재시도하지 않습니다.
            일반 일정 변경과 같은 재계산·전체 롤백 규칙을 적용하고 변경 전후·처리자·사유를 보존합니다. CSV에는 이 예외를 적용하지 않습니다.
            """)
    public CourseScheduleResponse.Updated correctEndDate(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId,
            @Valid @RequestBody CorrectCourseEndDateRequest request
    ) {
        return service.correctEndDate(user, courseId, request);
    }

    // 현재 일정 조회 권한으로 실제 변경 이력만 페이지 조회
    @GetMapping("/courses/{courseId}/schedule-changes")
    @Operation(summary = "과정 일정 변경 이력", description = """
            보관되지 않은 과정의 실제 일정 변경만 조회합니다. 최초 등록·동일 값·배정만 변경한 작업은 제외합니다.

            시각·ID 내림차순, page는 0부터, size는 1~100입니다. 이름은 현재 값이며 역할·사유·날짜·시각은 변경 당시 값입니다.
            """)
    public CourseScheduleResponse.ChangePage changes(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return service.changes(user, courseId, page, size);
    }
}

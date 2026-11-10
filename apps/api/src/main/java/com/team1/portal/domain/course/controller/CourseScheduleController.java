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
        @ApiResponse(responseCode = "409", description = "CONFLICT: 보관·종료·오래된 버전·기준 종류 전환 재구성 미지원",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 변경·재계산·이력 저장 실패, 전체 롤백",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class CourseScheduleController {
    private final CourseScheduleService service;

    // 일정 변경 역할·범위를 충족하는 사용자의 최소 일정과 현재 권한 조회
    @GetMapping("/courses/{courseId}/schedule-context")
    @Operation(summary = "과정 일정 수정 정보", description = """
            관리자·해당 조직의 조직 단위 리더·현재 배정된 담당자가 일정과 과정 version을 조회합니다.
            영역 리더·열람 전용 역할만으로는 조회할 수 없고 다른 영역 담당자 목록은 포함하지 않습니다.

            종료 과정도 조회할 수 있지만 일반 수정은 불가하며 관리자만 canCorrectEndDate가 true입니다.
            폐쇄 조직은 담당자에게 공개하지 않으며 조직 리더도 지정 조직만 조회합니다. 보관 과정은 409입니다.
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
            프론트는 schedule-context 응답의 course.version을 보관해 요청에 그대로 보내고,
            성공하면 응답의 course.version과 현재 정보로 화면 상태를 갱신합니다. 직접 버전을 증가시키지 않습니다.

            409이면 최신 정보·권한을 재조회하고 사용자 확인 후 요청을 재구성합니다.
            종료·보관 등 상태 제약도 확인하며 version만 바꿔 자동 재시도하지 않습니다.

            일정 조회와 같은 역할·범위에서 현재 과정 version과 시작일·종료일 중 하나 이상을 보냅니다.
            날짜 생략은 기존 값 유지이며 명시적 null과 다른 변경 필드는 400입니다.

            저장된 기존 종료일이 KST 오늘보다 이전이면 미래로 연장하는 요청도 409입니다.
            종료일 당일까지는 새 종료일을 과거로 정정할 수 있습니다. 오래된 version과 보관 과정도 409입니다.

            실제 변경만 일정 개정·과정 version을 증가시키고 미완료 업무를 재계산합니다.
            완료·상시 메모는 보존하며 완료 불일치는 별도 기록합니다. 동일 기준 종류의 재계산만 지원합니다.

            같은 값이면 권한·종료 여부·version을 확인한 뒤 200과 모든 건수 0을 반환하며 이력을 만들지 않습니다.
            변경·재계산·감사는 한 트랜잭션이며 실패하면 모두 롤백합니다.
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
            프론트는 schedule-context 응답의 course.version을 보관해 요청에 그대로 보내고,
            성공하면 응답의 course.version과 현재 정보로 화면 상태를 갱신합니다. 직접 버전을 증가시키지 않습니다.

            409이면 최신 정보·권한을 재조회하고 사용자 확인 후 요청을 재구성합니다.
            종료·보관 등 상태 제약도 확인하며 version만 바꿔 자동 재시도하지 않습니다.

            관리자만 이미 종료된 과정에 현재 version·새 종료일·1~1000자 사유를 보냅니다.
            종료일은 기존 시작일 이상이어야 하며 시작일 등 다른 필드는 변경할 수 없습니다.

            종료되지 않은 과정·보관 과정·동일 종료일·오래된 version은 409입니다.
            새 종료일은 과거·오늘·미래를 허용하며 일반 일정 변경과 같은 재계산·원자적 저장 규칙을 사용합니다.

            실제 관리자·당시 역할·변경 전후·시각·사유를 이력에 보존합니다. CSV에는 이 예외를 적용하지 않습니다.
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
            일정 수정 정보와 같은 현재 역할·범위를 검사하고 실제 일정 변경만 조회합니다.
            최초 등록·동일 값 요청·배정만 변경한 기록은 포함하지 않습니다.

            시각·ID 내림차순이며 page는 0부터, size는 1~100입니다.
            처리자 이름은 현재 값, 역할·사유·날짜·시각은 변경 당시 값입니다.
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

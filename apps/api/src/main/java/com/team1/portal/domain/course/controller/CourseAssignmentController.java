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
            관리자 또는 전체 배정을 조회할 수 있고 해당 과정의 처리 범위를 가진 리더만 조회합니다.
            일부 영역만 조회할 수 있는 리더·담당자·열람 전용 역할만으로는 전체 배정을 공개하지 않습니다.

            과정 version과 현재 담당자의 ID·이름·상태를 반환하며 비활성 담당자도 유지합니다.
            전체 조회 권한과 리더의 실제 처리 영역은 구분합니다.

            종료 과정은 조회할 수 있지만 일반 교체 권한은 false이며 관리자 예외 범위를 별도로 표시합니다.
            보관 과정은 409입니다. permissions는 현재 역할·배정·날짜 기준이며 실제 후보·추가·삭제 검사는 PUT에서 수행합니다.

            일반 교체·관리자 종료 예외를 제공하며 기존 과정 후보는 담당 배정 후보 조회에 courseId를 전달합니다.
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
            프론트는 assignment-context 응답의 course.version을 보관해 요청에 그대로 보내고,
            성공하면 응답의 course.version과 현재 정보로 화면 상태를 갱신합니다. 직접 버전을 증가시키지 않습니다.

            409이면 최신 정보·권한을 재조회하고 사용자 확인 후 요청을 재구성합니다.
            종료·보관 등 상태 제약도 확인하며 version만 바꿔 자동 재시도하지 않습니다.

            현재 과정 version과 전체 assignees 목록을 보냅니다. 생략한 영역·빈 userIds는 해제이며 []는 전체 해제입니다.
            중복 영역·같은 영역의 중복 사용자와 잘못된 신규 후보는 400입니다.

            관리자는 전체 영역을 변경하며 리더는 전체 조회가 허용되는 과정에서 처리 범위의 비활성 담당자만 교체합니다.
            리더는 정상 담당자를 삭제하거나 권한 밖 배정을 생략해 지울 수 없고 교체 영역에 정상 후보가 한 명 이상 남아야 합니다.

            새 담당자는 같은 조직·활성 영역의 ACTIVE ASSIGNEE 후보여야 합니다. 기존 비활성 배정의 동일 유지도 가능합니다.
            저장된 종료일이 KST 오늘보다 이전인 과정·보관 과정·오래된 version은 409입니다.

            실제 차이만 추가·삭제하고 과정 version·감사 기록을 한 번 갱신합니다.
            동일 배정은 상태·권한·version 검사 후 200과 변경 건수 0이며 version·감사 이력을 늘리지 않습니다.

            일정·업무 상태·마감·과거 처리자는 변경하지 않습니다. 영향 건수는 변경 영역의 기존 비대체 TODO 기준입니다.
            과정·배정·감사는 한 트랜잭션이며 실패하면 모두 롤백합니다.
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
            프론트는 assignment-context 응답의 course.version을 보관해 요청에 그대로 보내고,
            성공하면 응답의 course.version과 현재 정보로 화면 상태를 갱신합니다. 직접 버전을 증가시키지 않습니다.

            409이면 최신 정보·권한을 재조회하고 사용자 확인 후 요청을 재구성합니다.
            종료·보관 등 상태 제약도 확인하며 version만 바꿔 자동 재시도하지 않습니다.

            관리자만 이미 종료된 과정에 현재 version·전체 assignees·공백 제거 후 1~1000자 reason을 보냅니다.
            아직 종료되지 않은 과정·보관 과정·동일 배정·오래된 version은 409입니다.

            후보·중복 검사는 일반 교체와 같으며 실제 처리자·시각·변경 전후·사유를 감사에 보존합니다.
            종료일·업무 마감·완료 이력은 변경하지 않고 변경 영역의 기존 비대체 TODO 수를 반환합니다.

            다른 조직 대리 지정이나 본인 인계로 권한을 확대하지 않습니다. 일반 교체와 같은 원자적 저장을 적용합니다.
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

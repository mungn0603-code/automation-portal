package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.dto.UpdateCourseRequest;
import com.team1.portal.domain.course.service.CourseService;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.ExampleObject;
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
@RequestMapping("/api/admin/courses")
@RequiredArgsConstructor
@Tag(name = "과정")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 입력·배정 후보·페이지 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class CourseController {
    private final CourseService service;

    // 관리자 신규 과정 등록과 담당 배정·할 일 자동 생성
    @PostMapping
    @Operation(summary = "과정 등록과 할 일 자동 생성", description = """
            관리자가 활성 사업·조직에 과정을 등록하고 영역별 공동 담당자를 지정합니다.

            폐쇄된 조직에는 신규 과정을 등록할 수 없으며 orgUnitId 입력 오류로 반환합니다.

            양끝 포함 180일 이상은 LONG, 미만은 SHORT로 서버에서 계산합니다.

            담당자는 같은 조직·영역의 활성 ASSIGNEE 조건을 다시 검사합니다. 미배정 등록도 가능합니다.

            해당 사업의 활성 템플릿으로 단일·월 주기·상시 업무를 생성합니다.
            장단기 오프셋을 우선 적용하고 공휴일·주말이면 이전 영업일로 당깁니다.

            과정·배정·할 일은 한 트랜잭션으로 저장하며 실패 시 전체 롤백합니다.

            응답의 assignees[].users는 현재 담당자의 ID·이름·상태를 제공합니다.

            isReadOnly는 과정 정보 수정 제한이며 KST 오늘이 종료일보다 늦으면 true입니다.
            과거 과정도 등록할 수 있습니다.

            할 일의 완료·확인·취소는 날짜 경과만으로 제한하지 않습니다.

            활성 템플릿이 없으면 generatedTaskCount=0입니다.

            외부 키는 시스템 전체에서 고유해야 합니다.
            """, requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(schema = @Schema(implementation = CreateCourseRequest.class),
                    examples = @ExampleObject(value = """
                            {
                              "businessId": "1",
                              "externalKey": "C-EXAMPLE-01",
                              "orgUnitId": "1",
                              "name": "예시 과정 1",
                              "startDate": "2027-01-31",
                              "endDate": "2027-03-31",
                              "capacity": 30,
                              "assignees": [{"areaId": "1", "userIds": []}]
                            }
                            """))))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "과정·배정·할 일 저장 완료. Location은 과정 상세 경로",
                    content = @Content(schema = @Schema(implementation = CourseResponse.Created.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 시스템 전체 외부 키 중복",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<CourseResponse.Created> create(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody CreateCourseRequest request
    ) {
        var response = service.create(user, request);
        return ResponseEntity.created(URI.create("/api/admin/courses/" + response.course().id())).body(response);
    }

    // 관리자만 과정 이름·정원을 수정하고 실제 변경에만 버전·감사 이력을 반영
    @PatchMapping("/{courseId}")
    @Operation(summary = "과정 이름·정원 수정", description = """
            프론트는 관리자 과정 상세 응답의 course.version을 보관해 요청에 그대로 보내고,
            성공하면 응답의 course.version과 현재 정보로 화면 상태를 갱신합니다. 직접 버전을 증가시키지 않습니다.

            409이면 최신 정보·권한을 재조회하고 사용자 확인 후 요청을 재구성합니다.
            종료·보관 등 상태 제약도 확인하며 version만 바꿔 자동 재시도하지 않습니다.

            관리자가 현재 과정 version과 이름·정원 중 하나 이상을 보냅니다.
            이름은 공백 제거 후 1~255자이며 명시적 null은 거부합니다.

            생략한 값은 유지하며 capacity=null은 정원 제거입니다.
            일정·사업·외부 키·조직·담당 배정 등 다른 변경 필드는 거부합니다.

            과정 잠금 안에서 권한·저장된 종료일·보관 상태·version을 검사합니다.
            종료·보관 과정과 오래된 version은 409입니다. 종료일 당일까지는 수정할 수 있습니다.

            실제 변경에만 과정 version을 증가시키고 관리자·변경 전후·시각을 감사에 기록합니다.
            동일 값은 200이며 version·감사 이력을 늘리지 않습니다. 이 경우도 상태·version을 검사합니다.

            일정 개정·업무 마감·현재 배정·처리 기록은 변경하지 않습니다.
            변경과 감사 저장은 같은 트랜잭션이며 실패하면 함께 롤백합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "과정 이름·정원 수정 결과"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 과정",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 종료·보관 과정 또는 오래된 version",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public CourseResponse update(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String courseId,
            @Valid @RequestBody UpdateCourseRequest request
    ) {
        return service.update(user, courseId, request);
    }

    // 관리자 사업별 활성 과정 목록 조회
    @GetMapping
    @Operation(summary = "과정 목록", description = """
            관리자가 사업별 삭제·보관되지 않은 과정과 현재 배정을 조회합니다.

            assignees[].users에 현재 담당자의 이름·상태를 포함하며 기존 비활성 담당자도 유지합니다.

            isReadOnly는 과정 정보 수정 제한이며 KST 오늘이 종료일보다 늦으면 true입니다.
            종료일 당일까지는 날짜만으로 제한하지 않고, 할 일 처리의 읽기 전용 여부와 구분합니다.

            id 내림차순이며 page는 0부터 시작하고 size는 1~100입니다.

            보관 목록·삭제·복원은 아직 지원하지 않습니다.
            """)
    @ApiResponse(responseCode = "200", description = "목록 조회 완료. 데이터가 없으면 items=[]")
    public CourseResponse.CoursePage list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "조회할 사업 ID", example = "1")
            @RequestParam String businessId,
            @Parameter(description = "0부터 시작하는 페이지. 조회 가능한 페이지 범위를 초과하면 400을 반환합니다.", schema = @Schema(minimum = "0"))
            @RequestParam(defaultValue = "0") int page,
            @Parameter(description = "페이지당 최대 항목 수", schema = @Schema(minimum = "1", maximum = "100"))
            @RequestParam(defaultValue = "20") int size,
            @Parameter(description = "현재 active만 지원", example = "active")
            @RequestParam(defaultValue = "active") String state
    ) {
        if (!"active".equals(state)) {
            throw new com.team1.portal.global.exception.BusinessException(
                    com.team1.portal.global.exception.ErrorCode.VALIDATION_ERROR,
                    java.util.List.of(new ErrorResponse.FieldError("state", "현재 active 목록만 지원합니다."))
            );
        }
        return service.list(user, businessId, page, size);
    }

    // 관리자 과정 상세와 현재 배정 조회
    @GetMapping("/{courseId}")
    @Operation(summary = "과정 상세", description = """
            관리자가 삭제·보관되지 않은 과정의 등록값·과정 version·현재 배정을 조회합니다.

            assignees[].users는 현재 담당자의 ID·이름·상태이며 비활성 담당자도 포함합니다.
            미배정 영역은 assignees에서 생략합니다.

            isReadOnly는 과정 정보 수정 제한이며 KST 오늘이 종료일보다 늦으면 true입니다.
            false가 변경 권한을 부여하지는 않습니다.

            할 일 완료·확인·취소는 날짜 경과만으로 제한하지 않습니다.

            리더의 배정 변경용 조회는 /api/courses/{courseId}/assignment-context를 사용합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "상세 조회 완료"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없거나 삭제·보관된 과정",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public CourseResponse detail(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "등록·목록에서 확인한 과정 ID", example = "21")
            @PathVariable String courseId
    ) {
        return service.detail(user, courseId);
    }
}

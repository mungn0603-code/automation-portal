package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.dto.CourseListFilter;
import org.springdoc.core.annotations.ParameterObject;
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
            관리자가 활성 사업·활성·미폐쇄 조직에 과정을 등록합니다. externalKey는 시스템 전체에서 고유해야 합니다.
            담당자는 같은 조직·영역의 ACTIVE ASSIGNEE이며 미배정·과거 과정 등록도 가능합니다.

            양끝 포함 180일 이상은 LONG, 미만은 SHORT입니다. 활성 템플릿으로 할 일을 생성하고 주말·휴일 마감은 이전 영업일로 당깁니다.
            과정·배정·할 일은 함께 저장하며 generatedTaskCount는 실제 생성 수입니다. 활성 템플릿이 없으면 0입니다.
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
            관리자가 현재 과정 version과 name·capacity 중 하나 이상을 보냅니다.
            생략은 유지, capacity=null은 정원 제거이며 name=null과 다른 변경 필드는 400입니다.

            종료·보관 과정 또는 오래된 version은 409입니다. 충돌 시 최신 상세를 조회하고 사용자 확인 후 다시 저장합니다.
            실제 변경만 version·감사를 갱신하며 동일 값은 200입니다. 일정·배정·업무는 변경하지 않습니다.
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

    // 관리자 사업별 미보관·보관 과정 목록 조회
    @GetMapping
    @Operation(summary = "과정 목록", description = """
            관리자가 businessId에 속한 과정을 ID 내림차순으로 조회합니다. state는 active(기본)·archived입니다.
            기본 페이지는 0/20이며 size는 1~100입니다.

            q로 과정명·외부 키를 대소문자 구분 없이 부분 검색하고 orgUnitId로 조직을 필터링합니다.
            검색어 앞뒤 공백은 제거하며 공백만 입력하면 검색하지 않습니다. %·_는 일반 문자로 검색합니다.

            progressStatus는 KST 오늘 기준 예정·진행 중·종료입니다. needsAssignmentReview=true는 미배정 또는 비활성 담당자가 있는 과정입니다.
            배정 확인 체크박스를 해제하면 needsAssignmentReview를 생략합니다.

            assignees[].users는 비활성 사용자를 포함한 현재 배정입니다. 보관되었거나 KST 오늘이 종료일보다 늦으면 course.isReadOnly=true입니다.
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
            @Parameter(description = "보관 여부", schema = @Schema(allowableValues = {"active", "archived"}), example = "active")
            @RequestParam(defaultValue = "active") String state,
            @ParameterObject @ModelAttribute CourseListFilter filter
    ) {
        if (!"active".equals(state) && !"archived".equals(state)) {
            throw new com.team1.portal.global.exception.BusinessException(
                    com.team1.portal.global.exception.ErrorCode.VALIDATION_ERROR,
                    java.util.List.of(new ErrorResponse.FieldError("state", "active 또는 archived를 선택해 주세요."))
            );
        }
        return service.list(user, businessId, page, size, filter, state);
    }

    // 관리자 과정 상세와 현재 배정 조회
    @GetMapping("/{courseId}")
    @Operation(summary = "과정 상세", description = """
            관리자가 보관 과정을 포함한 과정 정보·version·현재 배정을 조회합니다. 조직명·영역명과 비활성 담당자를 포함한 이름·이메일·상태를 제공하며 미배정 영역은 생략합니다.

            보관되었거나 KST 오늘이 종료일보다 늦으면 course.isReadOnly=true입니다. 할 일 처리의 날짜 제한과는 별개입니다.
            리더의 배정 변경 화면은 assignment-context를 사용합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "상세 조회 완료"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없거나 실제 삭제된 과정",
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

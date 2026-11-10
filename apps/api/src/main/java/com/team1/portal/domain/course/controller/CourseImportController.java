package com.team1.portal.domain.course.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.course.dto.CourseImportResponse;
import com.team1.portal.domain.course.dto.CancelCourseImportRequest;
import com.team1.portal.domain.course.dto.ApplyCourseImportRequest;
import jakarta.validation.Valid;
import com.team1.portal.domain.course.service.CourseImportService;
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
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@Tag(name = "과정 CSV 가져오기")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 파일·요청·페이지 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 저장·조회 실패",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class CourseImportController {
    private final CourseImportService service;

    // 파일을 판정해 가져오기 작업과 행을 저장하며 실제 과정은 변경하지 않음
    @PostMapping(value = "/courses/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "과정 CSV 미리보기", description = """
            관리자가 multipart의 businessId·UTF-8 CSV file과 dryRun=true를 보냅니다. 최대 10MiB·데이터 10,000행입니다.
            파일 형식 오류·NUL은 400이며 작업을 저장하지 않습니다. 행 값·참조 오류는 200 응답의 행별 errors에 저장합니다.

            기존 과정의 생략된 정원·배정 열은 유지하고 빈 셀은 제거합니다. 없는 이메일은 경고 후 제외합니다.
            비활성 사업의 신규 등록, 비활성·폐쇄 조직으로의 등록·이동, 종료 과정 변경·보관 과정 재등록은 행 오류입니다.
            조직 이동 시 생략한 기존 배정의 비활성 영역은 org_unit 오류로 안내합니다.

            과정·배정·할 일은 변경하지 않습니다. canApply는 행 오류가 없는 PREVIEW 여부이며 경고 확인·적용 직전 재검사는 별도입니다.
            """)
    @ApiResponse(responseCode = "200", description = "미리보기 저장 완료. 행 오류가 있어도 결과 저장")
    public CourseImportResponse upload(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "등록된 사업 ID. 비활성 사업은 기존 과정 재입력·수정만 허용", example = "1", required = true)
            @RequestParam(defaultValue = "") String businessId,
            @Parameter(description = "필수 true. 생략·false는 400", example = "true", required = true)
            @RequestParam(defaultValue = "") String dryRun,
            @Parameter(description = "최대 10MiB UTF-8 CSV", required = true)
            @RequestPart(required = false) MultipartFile file
    ) {
        return service.upload(user, businessId, dryRun, file);
    }

    // 현재 데이터 재검사 뒤 실제 반영하고 동일 요청에는 저장된 적용 결과 반환
    @PostMapping("/imports/{jobId}/apply")
    @Operation(summary = "과정 CSV 적용", description = """
            관리자가 최초 미리보기의 job.version과 confirmedWarningKeys를 보냅니다. 경고가 없어도 []가 필수입니다.
            화면에는 모든 페이지의 warnings[].message를 표시하고 사용자 확인 후 key를 그대로 보냅니다. 키 조립·자동 확인은 하지 않습니다.

            행 오류·작업 상태·version·미리보기 기준 변경은 409입니다. 모든 행의 과정 version·참조를 재검사하고 신규 생성·일정 변경은 템플릿·휴일도 대조합니다.
            일정 변경 대상의 업무 상태 변화는 충돌이며 무변경·정보·조직·배정만 변경하는 과정의 업무 완료는 충돌 사유가 아닙니다.

            파일 전체를 한 트랜잭션으로 적용합니다. 일정 변경은 미완료만 재계산하고 완료 기록은 보존합니다. 파일에 없는 과정은 유지합니다.
            일부 행 적용·오류 행 건너뛰기는 지원하지 않습니다.

            동일 적용 재전송은 최초 version·경고 키를 유지하면 현재 관리자 권한 검사 후 저장된 결과를 반환합니다.
            409이면 작업을 재조회하고 기준 변경 시 새 미리보기·경고 확인을 진행합니다. version만 바꿔 자동 재시도하지 않습니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "적용 완료 또는 동일 요청의 저장된 결과"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 가져오기 작업"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 작업·데이터·미리보기 기준 변경")
    })
    public CourseImportResponse apply(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String jobId,
            @Valid @RequestBody ApplyCourseImportRequest request
    ) {
        return service.apply(user, jobId, request);
    }

    // 미리보기 작업만 취소하며 저장된 행과 실제 과정은 유지
    @PostMapping("/imports/{jobId}/cancel")
    @Operation(summary = "과정 CSV 미리보기 취소", description = """
            관리자가 현재 job.version으로 PREVIEW를 취소합니다. 업로드한 관리자와 달라도 가능합니다.
            오래된 version 또는 APPLIED·CANCELLED 작업은 409이며 같은 취소 재요청도 409입니다.

            성공 시 CANCELLED와 증가한 version을 반환합니다. 저장된 작업·행은 조회할 수 있고 과정·배정·할 일은 유지합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "미리보기 취소 완료"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 가져오기 작업",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 오래된 version 또는 적용·취소된 작업",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public CourseImportResponse cancel(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String jobId,
            @Valid @RequestBody CancelCourseImportRequest request
    ) {
        return service.cancel(user, jobId, request);
    }

    // 다른 관리자가 만든 작업도 현재 관리자 권한으로 조회
    @GetMapping("/imports/{jobId}")
    @Operation(summary = "과정 가져오기 작업 조회", description = """
            관리자가 저장된 미리보기 요약·경고·상태·적용 결과를 조회합니다.
            다른 관리자가 만든 작업과 적용·취소된 작업도 조회할 수 있습니다.
            """)
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 가져오기 작업")
    public CourseImportResponse detail(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String jobId
    ) {
        return service.detail(user, jobId);
    }

    // 행별 판정과 오류·경고를 저장된 원래 번호 순으로 조회
    @GetMapping("/imports/{jobId}/rows")
    @Operation(summary = "과정 CSV 행 판정 조회", description = """
            관리자가 저장된 행 판정·변경 전후·오류·경고를 CSV 레코드 번호 오름차순으로 조회합니다.
            page는 0부터, size는 1~100입니다. 내부 적용 입력은 반환하지 않습니다.
            """)
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 가져오기 작업")
    public CourseImportResponse.RowPage rows(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String jobId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return service.rows(user, jobId, page, size);
    }

    // 미리보기 당시 파일에 없던 기존 과정 목록을 안내용으로 조회
    @GetMapping("/imports/{jobId}/missing-courses")
    @Operation(summary = "CSV에 없는 기존 과정 조회", description = """
            관리자가 미리보기 당시 같은 사업의 미보관 과정 중 파일에 없던 과정을 ID 오름차순으로 조회합니다.
            안내용 목록이며 현재 DB로 다시 계산하거나 과정을 변경하지 않습니다. page는 0부터, size는 1~100입니다.
            """)
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 가져오기 작업")
    public CourseImportResponse.MissingCoursePage missingCourses(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String jobId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return service.missingCourses(user, jobId, page, size);
    }
}

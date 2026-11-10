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
            활성 관리자가 businessId와 UTF-8 CSV file을 multipart로 보내며 dryRun=true가 필수입니다.

            비활성 사업은 기존 과정 재입력·수정만 허용하며 신규 등록은 행 오류입니다.
            신규·조직 이동은 활성·미폐쇄 조직만 허용하고 폐쇄 조직은 행 오류 메시지로 안내합니다.

            최대 10MiB·데이터 10,000행을 지원하고 파일 형식 오류·NUL 문자는 400으로 반환하며 저장하지 않습니다.
            값·참조 오류는 행별로 모아 200 미리보기에 저장합니다.

            기존 과정의 생략된 정원·배정 열은 유지하며 빈 셀은 제거합니다.
            조직 이동 시 생략된 기존 배정에 비활성 영역이 있으면 org_unit 오류로 원인을 안내합니다.
            없는 이메일만 경고 후 제외하고 종료 과정 변경·보관 과정 재등록은 거부합니다.

            작업과 모든 행은 한 트랜잭션으로 저장하며 과정·배정·할 일은 변경하지 않습니다.
            응답의 canApply는 행 오류가 없는 미리보기인지 표시합니다.

            미리보기 적용·취소를 제공합니다. 적용 시 저장된 비교 기준과 현재 데이터를 다시 검사합니다.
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
            활성 관리자가 최초 미리보기 작업 version과 confirmedWarningKeys를 보냅니다.
            경고가 없어도 빈 배열이 필수이며 누락·알 수 없는 키·중복·미지원 필드는 400입니다.

            화면에는 행 조회의 warnings[].message를 표시하고 모든 페이지의 경고를 확인할 수 있게 합니다.
            사용자 확인 후 warnings[].key를 해석·조립하지 않고 confirmedWarningKeys로 그대로 보냅니다.
            canApply=true는 사용자 경고 확인 완료를 의미하지 않으며 새 미리보기에서는 다시 확인합니다.

            작업과 변경 과정을 잠그고 일정 변경 대상의 현재 업무 상태를 미리보기와 대조합니다.
            모든 행의 과정 version·입력·참조를 재검사하며 신규 생성·일정 변경은 템플릿·휴일도 대조합니다.
            무변경 행은 과정·업무를 잠그지 않습니다. 무변경·정보·조직·배정만 변경하는 과정은 업무 완료만으로 적용을 막지 않습니다.
            배정 변경 영향 건수는 적용 시 변경 영역의 현재 TODO를 잠가 계산합니다.
            행 오류, 오래된 version, 취소된 작업 또는 미리보기 뒤 변경이 있으면 409이며 새 미리보기가 필요합니다.
            미리보기 이후 기준이 변경된 경우 새로 미리보기해 주세요.

            과정·배정·업무·변경 이력·결과·APPLIED 상태를 하나의 트랜잭션으로 저장합니다.
            일정 변경은 미완료 업무만 재계산하고 완료 기록은 보존합니다. 이름·정원·조직·배정만 변경하면 마감을 재계산하지 않습니다.
            파일에 없는 과정은 변경하지 않습니다. 일부 행만 적용하거나 오류 행을 건너뛰는 옵션은 없습니다.

            같은 최초 version·확인 경고로 재전송하면 현재 관리자 권한 확인 후 저장된 결과를 반환합니다.
            과정·업무·감사 이력을 다시 생성하지 않습니다.

            성공 후 응답 job으로 화면 상태를 갱신하되 동일 적용 재전송은 최초 요청 값을 유지합니다.
            409이면 작업 상태를 재조회하고 미리보기 기준 변경 시 새 미리보기와 경고 확인을 진행합니다.
            version만 최신 값으로 바꿔 자동 재시도하지 않습니다.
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
            활성 관리자가 현재 가져오기 작업 version을 보내 PREVIEW 작업을 취소합니다.
            업로드한 관리자와 달라도 취소할 수 있습니다.

            작업 잠금을 사용하며 오래된 version, 이미 적용·취소된 작업은 409입니다.
            같은 취소를 다시 요청해도 409이며 취소자·시각을 다시 기록하지 않습니다.

            성공 시 CANCELLED와 증가한 작업 version을 반환하고 canApply는 false입니다.
            저장된 미리보기·행은 조회할 수 있으며 과정·배정·할 일은 변경하지 않습니다.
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
            현재 활성 관리자가 미리보기 당시 요약·경고와 저장된 작업 상태를 조회합니다.

            업로드 관리자만으로 조회를 제한하지 않습니다. 적용·취소 이후에도 저장된 작업과 결과를 조회합니다.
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
            활성 관리자가 미리보기 당시 행 판정·변경 전후·오류·경고를 원래 CSV 레코드 번호 순으로 조회합니다.

            내부 적용 입력은 공개하지 않습니다. page는 0부터 시작하며 size는 1~100입니다.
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
            활성 관리자가 미리보기 당시 같은 사업의 미보관 과정 중 파일에 없던 과정을 ID 순으로 조회합니다.

            이 목록은 안내용이며 실제 과정을 삭제하거나 변경하지 않습니다.
            현재 DB 목록으로 다시 계산하지 않으며 page는 0부터, size는 1~100입니다.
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

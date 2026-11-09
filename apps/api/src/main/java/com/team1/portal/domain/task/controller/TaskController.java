package com.team1.portal.domain.task.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.dto.TaskActionQuery;
import com.team1.portal.domain.task.dto.TaskActionResponse;
import com.team1.portal.domain.task.dto.TaskQuery;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.service.TaskCancellationService;
import com.team1.portal.domain.task.service.TaskCompletionService;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.task.service.TaskReviewService;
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
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tasks")
@RequiredArgsConstructor
@Tag(name = "할 일")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·날짜·범위·상태·페이지·완료·확인·취소 요청 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 서버 처리 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class TaskController {
    private final TaskReadService service;
    private final TaskCompletionService completion;
    private final TaskReviewService review;
    private final TaskCancellationService cancellation;

    // 현재 배정 담당자 또는 허용 범위 리더·관리자가 업무 완료
    @PostMapping("/{taskId}/complete")
    @Operation(summary = "할 일 완료", description = """
            배정된 담당자 또는 처리 범위 내 리더·관리자가 미완료 업무를 완료합니다.

            공동 담당 중 한 명이 처리하면 같은 업무가 완료되며 실제 처리자·역할·시각·메모를 기록합니다.
            복수 역할은 관리자, 허용 범위 리더, 배정 담당자 순으로 처리 역할을 결정합니다.

            과정 종료일·업무 마감일 경과만으로 차단하지 않습니다.
            상시·대체 업무와 보관 과정에는 완료 요청을 허용하지 않습니다.

            version은 마지막 조회 값이고 requestId는 요청별 UUID입니다.
            동일 사용자·대상·요청 내용의 재전송은 중복 저장 없이 현재 업무를 반환합니다.
            재전송에도 현재 권한을 검사하며 다른 내용의 requestId 재사용은 충돌입니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "완료 또는 동일 요청 재전송. 현재 task 반환"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 업무"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 오래된 버전·처리 불가 상태·requestId 재사용")
    })
    public TaskResponse complete(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "완료할 할 일 ID", example = "101")
            @PathVariable String taskId,
            @Valid @RequestBody CompleteTaskRequest request
    ) {
        return completion.complete(user, taskId, request);
    }

    // 허용 범위 리더·관리자가 완료된 확인 대상 업무를 확인
    @PostMapping("/{taskId}/review")
    @Operation(summary = "할 일 리더 확인", description = """
            requiresReview=true이고 DONE 상태인 업무를 범위 내 리더·관리자가 확인합니다.

            조직 리더는 지정 조직, 영역 리더는 지정 영역에서 처리합니다.
            폐쇄 조직은 리더·관리자가 처리하며 담당자·열람 전용 역할만으로는 확인할 수 없습니다.
            관리자 역할이 함께 있으면 관리자로 기록합니다.

            과정 종료일·업무 마감일 경과만으로 제한하지 않습니다.
            상시·대체 업무와 보관 과정에는 새 확인 요청을 허용하지 않습니다.

            version은 마지막 조회 값, requestId는 요청별 UUID입니다.
            같은 사용자의 동일 대상·내용 재전송은 중복 저장 없이 현재 업무를 반환합니다.
            재전송에도 현재 확인 권한을 검사하며 완료 요청의 UUID를 확인에 재사용할 수 없습니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "확인 또는 동일 요청 재전송. 현재 task 반환"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 업무"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 오래된 버전·확인 불가 상태·requestId 재사용")
    })
    public TaskResponse review(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "확인할 할 일 ID", example = "101")
            @PathVariable String taskId,
            @Valid @RequestBody ReviewTaskRequest request
    ) {
        return review.review(user, taskId, request);
    }

    // 완료 원본과 연결된 확인의 취소 권한을 모두 검사하고 미완료로 전환
    @PostMapping("/{taskId}/cancel-completion")
    @Operation(summary = "할 일 완료 취소", description = """
            DONE 또는 REVIEWED 업무의 현재 유효한 완료 이력을 취소합니다.

            담당자 역할로 처리한 원본은 범위 내 리더·관리자가 취소할 수 있습니다.
            리더·관리자 역할로 처리한 원본은 관리자만 취소할 수 있습니다.
            연결된 확인이 있으면 그 확인의 취소 권한도 검사하고 함께 해제합니다.

            원본 이력과 당시 스냅샷은 보존하고 현재 일정·템플릿·휴일로 미완료 마감을 재계산합니다.
            월 주기는 실제 기간으로 대응하며 같은 현재 업무가 있으면 원본을 대체 처리해 supersededByTaskId로 연결합니다.
            연결된 현재 업무의 완료 상태는 유지하고 별도 조회에서도 현재 권한을 검사합니다.
            템플릿 비활성만으로 취소를 제한하지 않으며 현재 계산 규칙을 적용합니다.
            기준 종류 변경·월 기간 대응 실패처럼 재구성이 필요하면 상태·이력을 유지하고 409를 반환합니다.
            종료일 경과만으로 제한하지 않으며 상시·보관·대체 업무는 거부합니다.

            version·requestId·targetActionLogId는 필수입니다.
            동일 사용자·대상·내용의 재전송은 현재 취소 권한 검사 후 중복 저장 없이 반환합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "완료 취소 또는 동일 요청 재전송"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 업무"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 상태·버전·유효 이력·재계산·요청 재사용 충돌")
    })
    public TaskResponse cancelCompletion(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String taskId,
            @Valid @RequestBody CancelTaskRequest request
    ) {
        return cancellation.cancelCompletion(user, taskId, request);
    }

    // 완료·마감은 보존하고 현재 유효한 확인만 취소
    @PostMapping("/{taskId}/cancel-review")
    @Operation(summary = "할 일 확인 취소", description = """
            REVIEWED 업무의 현재 유효한 확인 이력을 취소하고 DONE으로 돌립니다.

            원래 확인은 리더·관리자 역할이므로 관리자만 취소할 수 있습니다.
            완료 기록과 완료 당시 마감·스냅샷은 유지합니다.
            상시·보관·대체 업무는 거부하며 종료일 경과만으로 제한하지 않습니다.

            version·requestId·targetActionLogId는 필수입니다.
            동일 사용자·대상·내용의 재전송은 현재 취소 권한을 다시 검사하고 중복 저장 없이 반환합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "확인 취소 또는 동일 요청 재전송"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 업무"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 상태·버전·유효 이력·요청 재사용 충돌")
    })
    public TaskResponse cancelReview(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String taskId,
            @Valid @RequestBody CancelTaskRequest request
    ) {
        return cancellation.cancelReview(user, taskId, request);
    }

    // 세션의 현재 역할과 범위에 맞는 할 일 페이지 조회
    @GetMapping
    @Operation(summary = "할 일 목록", description = """
            현재 사용자의 조회 범위와 필터를 교집합으로 적용한 할 일 페이지를 조회합니다.

            businessId는 필수입니다.
            scope=mine은 현재 배정된 과정·영역이며 all도 권한을 확대하지 않습니다.

            담당자의 all은 소속 영역이 정확히 1개일 때 해당 영역의 allowCrossAreaView 설정을 따릅니다.
            소속 영역이 없거나 복수이면 타 영역 추가 조회를 허용하지 않으며, 별도 리더·관리자 권한은 유지합니다.
            허용돼도 자신의 배정 과정만 조회하며 다른 영역 완료·메모 권한은 부여하지 않습니다.

            마감일 오름차순(null 마지막), ID 오름차순입니다.
            보관·대체 업무는 목록에서 제외합니다.

            assignees는 현재 공동 담당자이며 비활성 사용자도 유지합니다.
            completedBy·reviewedBy는 취소되지 않은 실제 완료·확인 처리자입니다.

            isReadOnly는 보관·대체에 따른 변경 제한입니다.
            과정 종료일·업무 마감일 경과만으로 true가 되지 않습니다.
            false여도 완료·확인·취소 권한과 상태 조건을 각각 검사합니다.

            태그·문서 연결은 미지원으로 빈 배열입니다.

            과거 날짜별 보정 내역이 저장되지 않은 일반 업무는 shiftReasons·shiftDetails가 null입니다.
            """)
    @ApiResponse(responseCode = "200", description = "조회 완료. 결과가 없으면 items=[]")
    public TaskResponse.TaskPage list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ParameterObject @ModelAttribute TaskQuery query
    ) {
        return service.list(user, query);
    }

    // 상세와 같은 조회 권한으로 완료·확인·취소 원본 이력 반환
    @GetMapping("/{taskId}/actions")
    @Operation(summary = "할 일 처리 이력", description = """
            할 일 상세와 같은 조회 권한을 검사한 뒤 처리·취소 이력을 반환합니다.

            취소된 원본 기록도 포함하며 처리 시각 내림차순, 같은 시각에는 ID 내림차순입니다.
            page는 0부터 시작하고 size는 1~100이며 기본값은 각각 0과 20입니다.

            actor는 실제 처리자와 처리 당시 역할이며 이름은 현재 사용자 이름입니다.
            이력이 없거나 마지막 페이지를 넘으면 items=[]를 반환합니다.

            보관 과정은 관리자만 조회하며 대체 업무는 기존 상세 조회 범위를 따릅니다.
            연결 확인 해제는 원인 완료 취소의 causedByActionLogId를 반환하며 기존 미저장 기록은 null입니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "처리 이력 페이지 조회 완료"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 할 일")
    })
    public TaskActionResponse history(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "이력을 조회할 할 일 ID", example = "101")
            @PathVariable String taskId,
            @Valid @ParameterObject @ModelAttribute TaskActionQuery query
    ) {
        return service.history(user, taskId, query);
    }

    // 할 일의 조회 권한을 재검사하고 현재 배정·실제 처리·저장 스냅샷 반환
    @GetMapping("/{taskId}")
    @Operation(summary = "할 일 상세", description = """
            현재 사용자에게 조회가 허용된 할 일의 상세를 반환합니다.

            보관 과정의 상세는 관리자만 조회합니다.

            종료일이 지난 업무도 조회할 수 있습니다.
            날짜가 지났다는 이유만으로 할 일 처리를 제한하지 않으며 과정 정보 수정 제한과 구분합니다.

            대체된 업무의 상세는 기존 조회 범위로 제공하며 isReadOnly=true입니다.
            supersededByTaskId가 있으면 연결된 현재 업무를 별도로 조회할 수 있으며 그때도 현재 권한을 검사합니다.

            공동 담당자는 해당 과정·영역의 현재 배정이며 실제 완료·확인 처리자와 구분합니다.

            업무 내용·마감·보정 내역은 저장된 스냅샷이며 현재 템플릿·공휴일로 재계산하지 않습니다.

            태그·문서 연결은 빈 배열입니다.

            보정 상세가 없는 과거 일반 업무는 shiftReasons·shiftDetails가 null입니다.

            완료는 POST /api/tasks/{taskId}/complete, 확인은 POST /api/tasks/{taskId}/review로 처리합니다.
            상시 메모는 GET/POST /api/tasks/{taskId}/memos로 조회·추가합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "상세 조회 완료"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 할 일",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public TaskResponse detail(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "할 일 ID", example = "101")
            @PathVariable String taskId
    ) {
        return service.detail(user, taskId);
    }
}

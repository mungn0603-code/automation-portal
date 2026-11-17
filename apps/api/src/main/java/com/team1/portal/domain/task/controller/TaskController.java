package com.team1.portal.domain.task.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.task.dto.BulkReviewTaskRequest;
import com.team1.portal.domain.task.dto.BulkReviewTaskResponse;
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
            배정 담당자 또는 처리 범위의 리더·관리자가 TODO를 DONE으로 변경합니다. 공동 담당 중 한 명이 완료하면 같은 업무에 반영됩니다.
            실제 처리 역할은 관리자→범위 내 리더→배정 담당자 순입니다. 상시·대체 업무와 보관 과정은 거부하며 날짜 경과만으로 제한하지 않습니다.

            마지막 조회 version과 요청별 UUID requestId를 보냅니다. 동일 사용자·대상·내용 재전송은 현재 권한 검사 후 중복 저장 없이 현재 업무를 반환합니다.
            재전송은 최초 version을 유지하며 다른 내용·작업의 requestId 재사용은 409입니다.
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
            범위 내 리더·관리자가 requiresReview=true인 DONE 업무를 REVIEWED로 변경합니다.
            조직 리더는 지정 조직, 영역 리더는 지정 영역에서 처리합니다. 관리자 역할이 있으면 관리자로 기록합니다.
            상시·대체 업무와 보관 과정은 거부하며 날짜 경과만으로 제한하지 않습니다.

            마지막 조회 version과 요청별 UUID requestId를 보냅니다. 동일 사용자·대상·내용 재전송은 현재 확인 권한 검사 후 현재 업무를 반환합니다.
            재전송은 최초 version을 유지하며 완료 요청의 UUID를 확인에 재사용할 수 없습니다.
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

    // 선택 업무의 확인과 이력을 함께 저장하며 한 건이라도 실패하면 전체 변경을 취소한다.
    @PostMapping("/bulk-review")
    @Operation(summary = "할 일 일괄 확인", description = """
            관리자·리더가 업무별 taskId·version·서로 다른 requestId와 선택 메모를 보내 1~100건을 확인합니다.
            개별 확인과 같은 권한·상태 검사를 적용하며 한 건이라도 실패하면 이번 변경을 모두 취소합니다.

            재전송에는 최초 version·requestId·메모를 유지합니다. 응답은 요청 순서의 현재 업무입니다.
            업무별 처리 오류의 fieldErrors.field는 실패 항목을 items[0]처럼 0부터 시작하는 인덱스로 표시합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "전체 확인 성공 또는 동일 요청 재전송"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: 입력·건수·중복 오류"),
            @ApiResponse(responseCode = "403", description = "ACCESS_DENIED: 확인 권한 없음"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 업무"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 버전·상태·requestId 충돌")
    })
    public BulkReviewTaskResponse reviewBulk(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody BulkReviewTaskRequest request
    ) {
        return review.reviewBulk(user, request);
    }

    // 완료 원본과 연결된 확인의 취소 권한을 모두 검사하고 미완료로 전환
    @PostMapping("/{taskId}/cancel-completion")
    @Operation(summary = "할 일 완료 취소", description = """
            DONE·REVIEWED의 유효 완료 이력을 취소합니다. ASSIGNEE가 처리한 원본은 범위 내 리더·관리자, LEADER·ADMIN 원본은 관리자만 취소합니다.
            연결된 확인이 있으면 그 확인의 취소 권한도 충족해야 하며 함께 해제합니다.

            원본 스냅샷은 보존하고 현재 일정·템플릿·휴일로 미완료 마감을 재계산합니다. 월 주기는 실제 기간으로 대응합니다.
            같은 현재 업무가 있으면 원본을 대체하고 supersededByTaskId로 연결하며 현재 업무의 완료 상태는 유지합니다.
            기준 종류 변경·기간 대응 실패로 재구성이 필요하면 409입니다. 비활성 템플릿·날짜 경과만으로 제한하지 않으며 상시·보관·대체 업무는 거부합니다.

            version·requestId·targetActionLogId는 필수입니다. 동일 재전송은 최초 요청 값을 유지하며 현재 취소 권한 검사 후 중복 저장 없이 반환합니다.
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
            관리자가 REVIEWED의 유효 확인 이력을 취소해 DONE으로 변경합니다. 완료 기록·당시 마감·스냅샷은 유지합니다.
            상시·보관·대체 업무는 거부하며 날짜 경과만으로 제한하지 않습니다.

            version·requestId·targetActionLogId는 필수입니다. 동일 재전송은 최초 요청 값을 유지하며 현재 취소 권한 검사 후 중복 저장 없이 반환합니다.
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
            businessId는 필수이며 조회 권한과 필터의 교집합을 반환합니다. scope=mine은 현재 배정된 과정·영역, all도 권한을 확대하지 않습니다.
            담당자의 타 영역 조회는 소속 영역이 정확히 하나이고 allowCrossAreaView=true인 경우 자신의 배정 과정 안에서만 허용합니다.

            마감일(null 마지막)·ID 오름차순이며 보관·대체 업무는 제외합니다. assignees는 비활성 사용자를 포함한 현재 배정입니다.
            날짜 경과만으로 isReadOnly=true가 되지 않으며 완료·확인·취소 권한은 별도로 검사합니다.

            tagId는 업무에 저장된 태그를 기준으로 필터링합니다.
            보정 상세가 없는 과거 일반 업무의 shiftReasons·shiftDetails는 null입니다.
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
            상세 조회와 같은 권한으로 취소된 원본까지 반환합니다. 보관 과정은 관리자만 조회합니다.
            시각·ID 내림차순, page는 0부터, size는 1~100(기본 20)이며 빈 페이지는 items=[]입니다.

            actor.name은 현재 이름, role·시각은 처리 당시 값입니다. 연결 확인 해제의 causedByActionLogId는 원인 완료 취소 ID이며 미저장 기록은 null입니다.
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
            현재 조회 권한으로 업무 내용·마감·보정 스냅샷과 현재 공동 담당자, 실제 완료·확인 처리자를 반환합니다.
            조회 시 현재 템플릿·휴일로 재계산하지 않습니다.

            보정 상세가 없는 과거 일반 업무의 shiftReasons·shiftDetails는 null입니다.

            보관 과정은 관리자만 조회합니다. 대체 업무는 isReadOnly=true이며 supersededByTaskId의 현재 업무도 별도 권한 검사 후 조회합니다.
            과정 종료일·업무 마감일 경과만으로 할 일 처리를 제한하지 않습니다.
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

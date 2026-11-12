package com.team1.portal.domain.task.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.task.dto.CreateTaskMemoRequest;
import com.team1.portal.domain.task.dto.TaskActionQuery;
import com.team1.portal.domain.task.dto.TaskMemoResponse;
import com.team1.portal.domain.task.service.TaskMemoService;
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
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;

@RestController
@RequestMapping("/api/tasks/{taskId}/memos")
@RequiredArgsConstructor
@Tag(name = "할 일")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·UUID·내용·페이지 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료"),
        @ApiResponse(responseCode = "403", description = "ACCESS_DENIED / APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ORIGIN_NOT_ALLOWED"),
        @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 업무"),
        @ApiResponse(responseCode = "409", description = "CONFLICT: 일반 업무·작성 불가 상태·requestId 재사용")
})
public class TaskMemoController {
    private final TaskMemoService service;

    // 현재 처리 권한으로 상시 메모를 추가하며 최초 저장과 재전송을 구분
    @PostMapping
    @Operation(summary = "상시 업무 메모 추가", description = """
            ALWAYS 업무에 배정 담당자 또는 처리 범위의 리더·관리자가 메모를 추가합니다. 조회 전용 사용자는 작성할 수 없습니다.
            보관·대체 업무에는 새 메모를 추가할 수 없으며 날짜 경과만으로 제한하지 않습니다. 업무 상태·version·마감은 유지합니다.

            content는 trim 후 1~2000자, requestId는 요청별 UUID입니다. 동일 사용자·대상·내용 재전송은 현재 작성·조회 권한 검사 후 기존 메모를 반환합니다.
            저장 후 보관·대체되어도 재전송 판정이 먼저이며 보관 과정 결과는 관리자만 조회합니다. 권한 상실은 403, 다른 내용의 UUID 재사용은 409입니다.
            메모 수정·삭제는 지원하지 않습니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "새 메모 저장. Location은 메모 식별 경로이며 개별 조회 API 없음"),
            @ApiResponse(responseCode = "200", description = "같은 요청 재전송. 기존 메모 반환")
    })
    public ResponseEntity<TaskMemoResponse> add(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "상시 업무 ID") @PathVariable String taskId,
            @Valid @RequestBody CreateTaskMemoRequest request
    ) {
        var result = service.add(user, taskId, request);
        if (result.created()) {
            return ResponseEntity.created(URI.create("/api/tasks/" + taskId + "/memos/"
                    + result.response().memo().id())).body(result.response());
        }
        return ResponseEntity.ok(result.response());
    }

    // 상세 조회와 같은 현재 권한으로 상시 메모 이력 조회
    @GetMapping
    @Operation(summary = "상시 업무 메모 조회", description = """
            상세와 같은 조회 권한으로 ALWAYS 메모를 반환합니다. 조회 전용 사용자도 읽을 수 있으며 보관 과정은 관리자만 조회합니다.
            일반 업무에는 사용할 수 없습니다.

            시각·ID 내림차순, page는 0부터, size는 1~100(기본 20)이며 빈 페이지는 items=[]입니다.
            이름은 현재 값, 역할·시각은 작성 당시 값입니다.
            """)
    @ApiResponse(responseCode = "200", description = "메모 이력 페이지")
    public TaskMemoResponse.MemoPage list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(description = "상시 업무 ID") @PathVariable String taskId,
            @Valid @ParameterObject @ModelAttribute TaskActionQuery query
    ) {
        return service.list(user, taskId, query);
    }
}

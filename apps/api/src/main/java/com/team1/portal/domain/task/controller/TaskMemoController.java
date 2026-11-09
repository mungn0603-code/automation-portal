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
            ALWAYS 업무에 배정 담당자·처리 범위 내 리더·관리자가 메모를 누적합니다.

            다른 영역 조회 권한만 있거나 열람 전용이면 작성할 수 없습니다.
            보관·대체 업무에 새 메모를 작성할 수 없으며 종료일 경과만으로 제한하지 않습니다.
            작성자·역할·시각은 서버가 기록하고 할 일 상태·버전·마감은 변경하지 않습니다.

            content는 앞뒤 공백 제거 후 1~2000자이며 requestId는 요청별 UUID입니다.
            같은 사용자·대상·내용의 재전송은 현재 작성·조회 권한 검사 후 기존 메모를 반환합니다.
            저장 후 보관·대체되어도 동일 요청의 재전송은 신규 저장 상태 검사보다 먼저 처리합니다.
            보관 과정은 관리자만 재전송 결과를 조회할 수 있고 권한을 잃으면 403을 반환합니다.
            다른 내용의 UUID 재사용은 409이며 메모 수정·삭제는 제공하지 않습니다.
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
            ALWAYS 업무의 메모를 작성 시각 내림차순, 같은 시각이면 ID 내림차순으로 반환합니다.

            상세 조회와 같은 권한을 검사하며 다른 영역 조회만 허용된 사용자도 읽을 수 있습니다.
            보관 과정은 관리자만 조회합니다. 일반 업무에는 사용할 수 없습니다.

            page는 0부터, size는 1~100이며 기본값은 0과 20입니다.
            작성자 이름은 현재 이름, 역할과 작성 시각은 저장 당시 값입니다.
            이력이 없거나 마지막 페이지를 넘으면 items=[]를 반환합니다.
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

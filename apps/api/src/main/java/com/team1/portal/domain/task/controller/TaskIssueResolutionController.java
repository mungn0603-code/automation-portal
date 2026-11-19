package com.team1.portal.domain.task.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.task.dto.ResolveTaskIssueRequest;
import com.team1.portal.domain.task.dto.TaskIssueResponse;
import com.team1.portal.domain.task.service.TaskIssueResolutionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@Tag(name = "불일치 관리")
@SecurityRequirement(name = "sessionCookie")
public class TaskIssueResolutionController {
    private final TaskIssueResolutionService service;

    // 실제 처리 범위 안에서 해결 표시만 남기고 원래 완료·계산 기록을 유지한다.
    @PostMapping("/api/task-issues/{issueId}/resolve")
    @Operation(summary = "완료 업무 불일치 해결 표시", description = """
            관리자 또는 해당 업무의 처리 범위를 가진 실제 리더가 해결 메모를 선택적으로 남깁니다. 허용된 Origin이 필요합니다.

            업무 상태·완료·확인·발견 근거는 바꾸지 않습니다. 같은 사용자의 동일 메모 재전송은 기존 해결 결과를 반환합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "해결된 불일치 정보와 발견 당시 근거"),
            @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·메모·미지원 필드 오류"),
            @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
            @ApiResponse(responseCode = "403", description = "처리 범위·계정 상태·Origin 오류, VIEWER 변경 불가"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 불일치 또는 업무"),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 다른 해결 결과, 비활성 사업·보관 과정·대체 업무")
    })
    public ResponseEntity<TaskIssueResponse> resolve(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String issueId,
            @Valid @RequestBody ResolveTaskIssueRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.resolve(user, issueId, request));
    }
}

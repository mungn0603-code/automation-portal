package com.team1.portal.domain.task.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.task.dto.TaskIssueQuery;
import com.team1.portal.domain.task.dto.TaskIssueResponse;
import com.team1.portal.domain.task.service.TaskIssueReadService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/task-issues")
@Tag(name = "불일치 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·필터·페이지 오류"),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 로그인 필요"),
        @ApiResponse(responseCode = "403", description = "리더 조회 권한·범위 또는 계정 상태 오류"),
        @ApiResponse(responseCode = "404", description = "NOT_FOUND: 없는 사업 또는 불일치")
})
public class TaskIssueReadController {
    private final TaskIssueReadService service;

    // 허용된 업무 범위의 불일치와 동일 범위의 건수를 제공한다.
    @GetMapping
    @Operation(summary = "리더 불일치 목록", description = """
            리더·관리자·리더 화면 열람 전용이 업무 조회 범위 안에서 조회합니다. 기본은 미해결(OPEN), 페이지 0/20입니다.

            보관 과정·비활성 사업은 제외하며 발견 시각·ID 내림차순입니다.
            """)
    public ResponseEntity<TaskIssueResponse.Page> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @ModelAttribute @ParameterObject TaskIssueQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.visibleList(user, query));
    }

    // 당시 불일치 스냅샷을 읽으며 현재 업무와 해결 상태를 바꾸지 않는다.
    @GetMapping("/{issueId}")
    @Operation(summary = "리더 불일치 상세", description = "목록과 같은 업무 조회 범위에서 발견 당시 원래 완료 값과 예상 발생분을 조회합니다.")
    public ResponseEntity<TaskIssueResponse> detail(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String issueId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.visibleDetail(user, issueId));
    }
}

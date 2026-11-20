package com.team1.portal.domain.settingstransfer.controller;

import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.settingstransfer.dto.SettingsExport;
import com.team1.portal.domain.settingstransfer.service.SettingsExportService;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "설정 내보내기")
@SecurityRequirement(name = "sessionCookie")
public class SettingsExportController {
    private final SettingsExportService service;

    // 선택한 설정 종류를 캐시하지 않는 JSON 파일로 반환한다.
    @GetMapping(value = "/api/admin/export", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "설정 파일 내보내기", description = """
            관리자가 kind에 lists(목록), templates(템플릿), settings(설정값), intents(의도·예시 질문), qa(Q&A)를 지정해 내려받습니다.

            비활성 설정도 포함합니다. 파일은 사업 이름, 영역 코드, 의도 키 등 환경 간 식별자를 사용합니다.
            """)
    @ApiResponse(responseCode = "400", description = "지원하지 않거나 누락된 설정 종류")
    @ApiResponse(responseCode = "401", description = "로그인 필요")
    @ApiResponse(responseCode = "403", description = "관리자 권한 또는 계정 상태 오류")
    public ResponseEntity<SettingsExport> export(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) UserInfo user,
            @RequestParam(required = false) String kind
    ) {
        if (kind == null) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
        var file = service.export(user, kind);
        var disposition = ContentDisposition.attachment().filename("portal-" + file.kind() + ".json").build();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(file);
    }
}

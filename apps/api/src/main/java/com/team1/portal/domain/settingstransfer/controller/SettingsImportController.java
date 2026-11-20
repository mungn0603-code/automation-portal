package com.team1.portal.domain.settingstransfer.controller;

import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.settingstransfer.dto.SettingsImportPreview;
import com.team1.portal.domain.settingstransfer.service.SettingsImportPreviewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequiredArgsConstructor
@Tag(name = "설정 가져오기")
@SecurityRequirement(name = "sessionCookie")
public class SettingsImportController {
    private final SettingsImportPreviewService service;

    // 파일과 대상 환경의 참조를 확인하고 저장 없이 항목 수를 반환한다.
    @PostMapping(value = "/api/admin/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "설정 가져오기 미리보기", description = """
            관리자가 kind와 dryRun=true를 지정하고 내보낸 JSON 파일을 file로 첨부합니다.

            파일과 현재 환경의 참조를 검증하며 설정은 저장하지 않습니다. 허용된 Origin이 필요합니다.
            """)
    @ApiResponse(responseCode = "400", description = "파일 구조·값·참조 또는 dryRun 오류")
    @ApiResponse(responseCode = "401", description = "로그인 필요")
    @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태·Origin 오류")
    public ResponseEntity<SettingsImportPreview> preview(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) UserInfo user,
            @RequestParam(required = false) String kind,
            @RequestParam(defaultValue = "false") String dryRun,
            @RequestPart(required = false) MultipartFile file
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.preview(user, kind, dryRun, file));
    }
}

package com.team1.portal.domain.settingstransfer.controller;

import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.settingstransfer.dto.SettingsImportApplied;
import com.team1.portal.domain.settingstransfer.dto.SettingsImportPreview;
import com.team1.portal.domain.settingstransfer.service.SettingsImportApplyService;
import com.team1.portal.domain.settingstransfer.service.SettingsImportPreviewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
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
    private final SettingsImportApplyService applyService;

    // 명시한 모드에 따라 파일을 미리보기하거나 검증 후 적용한다.
    @PostMapping(value = "/api/admin/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "설정 가져오기", description = """
            관리자가 내보낸 JSON 파일을 file로 첨부합니다. 허용된 Origin이 필요합니다.

            적용 중 한 항목이라도 실패하면 파일 전체를 롤백합니다.
            """)
    @ApiResponse(responseCode = "200", description = "미리보기 또는 적용 결과", content = @Content(
            mediaType = MediaType.APPLICATION_JSON_VALUE,
            schema = @Schema(anyOf = {SettingsImportPreview.class, SettingsImportApplied.class})
    ))
    @ApiResponse(responseCode = "400", description = "파일 구조·값·참조 또는 dryRun 오류")
    @ApiResponse(responseCode = "401", description = "로그인 필요")
    @ApiResponse(responseCode = "403", description = "관리자 권한·계정 상태·Origin 오류")
    @ApiResponse(responseCode = "409", description = "대상 설정 이름 충돌 또는 동시 변경")
    public ResponseEntity<?> upload(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) UserInfo user,
            @Parameter(required = true, description = "파일과 같은 설정 종류")
            @RequestParam(required = false) String kind,
            @Parameter(required = true, description = "true는 미리보기, false는 적용")
            @RequestParam(required = false) String dryRun,
            @RequestPart(required = false) MultipartFile file
    ) {
        Object result = "false".equals(dryRun)
                ? applyService.apply(user, kind, file)
                : service.preview(user, kind, dryRun, file);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}

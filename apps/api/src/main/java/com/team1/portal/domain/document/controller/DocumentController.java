package com.team1.portal.domain.document.controller;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.document.dto.DocumentCreateRequest;
import com.team1.portal.domain.document.dto.DocumentLinkCreateRequest;
import com.team1.portal.domain.document.dto.DocumentCreateResponse;
import com.team1.portal.domain.document.dto.DocumentPageQuery;
import com.team1.portal.domain.document.dto.DocumentReplaceRequest;
import com.team1.portal.domain.document.dto.DocumentResponse;
import com.team1.portal.domain.document.service.DocumentService;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Encoding;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;

@RestController
@RequiredArgsConstructor
@Tag(name = "문서 관리")
@SecurityRequirement(name = "sessionCookie")
@ApiResponses({
        @ApiResponse(responseCode = "400", description = "VALIDATION_ERROR: ID·페이지·입력 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "401", description = "UNAUTHENTICATED: 세션 없음·만료",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "403", description = "계정·권한·Origin 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
        @ApiResponse(responseCode = "500", description = "INTERNAL_ERROR: 파일·저장 처리 오류",
                content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
})
public class DocumentController {
    private final DocumentService service;

    // 관리자 PDF와 메타데이터를 받아 저장 결과를 반환한다.
    @PostMapping(value = "/api/admin/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "PDF 문서 등록", description = """
            활성 관리자가 metadata JSON과 file PDF를 함께 전송합니다.

            등록 성공은 색인 완료를 뜻하지 않습니다.
            """, requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(
                    mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                    encoding = @Encoding(name = "metadata", contentType = MediaType.APPLICATION_JSON_VALUE)
            )
    ))
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "생성한 문서 ID·색인 대기 상태"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 활성 문서 종류 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 미삭제 문서의 제목 중복",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<DocumentCreateResponse> create(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestPart("metadata") DocumentCreateRequest request,
            @RequestPart("file") MultipartFile file
    ) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(service.create(user, request, file));
    }

    // 관리자 외부 링크와 메타데이터를 JSON으로 등록한다.
    @PostMapping(value = "/api/admin/documents/links", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "외부 링크 문서 등록", description = """
            활성 관리자가 HTTP(S) 주소와 문서 공개 범위를 등록합니다.

            외부 문서 내용은 수집·색인하지 않으며 목록의 주소로 열람합니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "생성한 링크 문서 ID·READY 상태"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 활성 문서 종류 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 미삭제 문서의 제목 중복",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<DocumentCreateResponse> createLink(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Valid @RequestBody DocumentLinkCreateRequest request
    ) {
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(service.createLink(user, request));
    }

    // 관리자에게 문서 종류 선택 항목을 제공한다.
    @GetMapping("/api/admin/document-types")
    @Operation(summary = "문서 종류 선택", description = "활성 관리자가 등록 가능한 문서 종류를 조회합니다.")
    public ResponseEntity<DocumentResponse.Types> types(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new DocumentResponse.Types(service.types(user)));
    }

    // 선택 사업에 공개된 문서를 활성 사용자에게 제공한다.
    @GetMapping("/api/documents")
    @Operation(summary = "문서 목록", description = "활성 사용자가 선택 사업에 공개된 미삭제 문서를 조회합니다.")
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 활성 사업 없음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<DocumentResponse.Page> list(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @RequestParam String businessId,
            @Valid @ParameterObject @ModelAttribute DocumentPageQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.list(user, businessId, false, "active", query));
    }

    // 관리자는 전체 문서와 삭제 정리 상태를 조회한다.
    @GetMapping("/api/admin/documents")
    @Operation(summary = "관리자 문서 목록", description = "활성 관리자가 state=active 또는 deleted 문서를 조회합니다.")
    public ResponseEntity<DocumentResponse.Page> adminList(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @Parameter(schema = @Schema(allowableValues = {"active", "deleted"}))
            @RequestParam(defaultValue = "active") String state,
            @Valid @ParameterObject @ModelAttribute DocumentPageQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.list(user, null, true, state, query));
    }

    // 사업 공개 범위를 확인한 뒤 브라우저 PDF 뷰어에서 열 수 있는 파일을 반환한다.
    @GetMapping("/api/documents/{documentId}/file")
    @Operation(summary = "PDF 열람", description = "활성 사용자가 선택 사업에 공개된 PDF를 사이트 안에서 열람합니다.")
    @ApiResponse(responseCode = "200", description = "PDF 원본",
            content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE,
                    schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "206", description = "Range 요청의 PDF 일부",
            content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE,
                    schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 접근 가능한 문서·파일 없음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "CONFLICT: PDF 파일이 아닌 LINK 문서",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<Resource> file(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId,
            @RequestParam String businessId
    ) {
        return fileResponse(service.file(user, documentId, businessId, false));
    }

    // 관리자는 공개 사업이 비활성이어도 미삭제 PDF를 확인할 수 있다.
    @GetMapping("/api/admin/documents/{documentId}/file")
    @Operation(summary = "관리자 PDF 열람", description = "활성 관리자가 미삭제 PDF를 열람합니다.")
    @ApiResponse(responseCode = "200", description = "PDF 원본",
            content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE,
                    schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "206", description = "Range 요청의 PDF 일부",
            content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE,
                    schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 접근 가능한 문서·파일 없음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "CONFLICT: PDF 파일이 아닌 LINK 문서",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<Resource> adminFile(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId
    ) {
        return fileResponse(service.file(user, documentId, null, true));
    }

    // 현재 내용 판을 확인해 새 PDF로 교체하고 이전 원본을 버전으로 보존한다.
    @PostMapping(value = "/api/admin/documents/{documentId}/file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "문서 PDF 교체", description = """
            활성 관리자가 metadata의 contentRevision과 새 file PDF를 전송합니다.

            문서 ID와 공개 범위는 유지하며 이전 파일은 버전으로 보존합니다. 새 파일은 재색인합니다.
            """, requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
            content = @Content(mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                    encoding = @Encoding(name = "metadata", contentType = MediaType.APPLICATION_JSON_VALUE))
    ))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "새 내용 판과 PENDING 상태"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 미삭제 문서 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 내용 판 불일치 또는 LINK 문서",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<DocumentResponse.Replaced> replace(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId,
            @Valid @RequestPart("metadata") DocumentReplaceRequest request,
            @RequestPart("file") MultipartFile file
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.replace(user, documentId, request, file));
    }

    // 과거 PDF를 새 내용 판으로 복원하고 재색인을 예약한다.
    @PostMapping(value = "/api/admin/documents/{documentId}/versions/{targetRevision}/restore",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "문서 과거 PDF 버전 복원", description = """
            활성 관리자가 복원할 과거 판을 경로에, 현재 contentRevision을 JSON 본문에 지정합니다.

            기존 판을 유지하며 선택한 PDF와 시행일을 새 판으로 복원하고 재색인합니다. 삭제 문서는 복원하지 않습니다.
            """)
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "새 내용 판과 PENDING 상태"),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 미삭제 문서·과거 판·원본 파일 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: 현재 판 불일치·현재 판 선택·LINK 문서 또는 판",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<DocumentResponse.Replaced> restoreVersion(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId,
            @PathVariable int targetRevision,
            @Valid @RequestBody DocumentReplaceRequest request
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.restoreVersion(user, documentId, targetRevision, request));
    }

    // 활성 사용자에게 선택 사업에 공개된 미삭제 문서의 보존된 내용 판 목록을 제공한다.
    @GetMapping("/api/documents/{documentId}/versions")
    @Operation(summary = "문서 버전 목록", description = "활성 사용자가 선택 사업에 공개된 미삭제 문서의 버전을 내용 판 내림차순으로 조회합니다.")
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 접근 가능한 미삭제 문서 없음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<DocumentResponse.VersionPage> versions(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId,
            @RequestParam String businessId,
            @Valid @ParameterObject @ModelAttribute DocumentPageQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.versions(user, documentId, businessId, false, query));
    }

    // 과거 PDF도 현재 문서의 공개 권한을 재검사해 제공한다.
    @GetMapping("/api/documents/{documentId}/versions/{contentRevision}/file")
    @Operation(summary = "문서 버전 PDF 열람", description = "활성 사용자가 선택 사업에 공개된 미삭제 문서의 지정한 내용 판 PDF를 열람합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "해당 판의 PDF 원본",
                    content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE,
                            schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "206", description = "Range 요청의 PDF 일부",
                    content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE)),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 접근 가능한 문서·내용 판·파일 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: PDF가 아닌 LINK 내용 판",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<Resource> versionFile(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId,
            @RequestParam String businessId,
            @PathVariable int contentRevision
    ) {
        return fileResponse(service.versionFile(user, documentId, contentRevision, businessId, false));
    }

    // 활성 관리자에게 미삭제 문서의 보존된 내용 판 목록을 제공한다.
    @GetMapping("/api/admin/documents/{documentId}/versions")
    @Operation(summary = "관리자 문서 버전 목록", description = "활성 관리자가 미삭제 문서의 버전을 내용 판 내림차순으로 조회합니다.")
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 접근 가능한 미삭제 문서 없음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<DocumentResponse.VersionPage> adminVersions(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId,
            @Valid @ParameterObject @ModelAttribute DocumentPageQuery query
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.versions(user, documentId, null, true, query));
    }

    // 과거 PDF도 현재 문서의 공개 권한을 재검사해 제공한다.
    @GetMapping("/api/admin/documents/{documentId}/versions/{contentRevision}/file")
    @Operation(summary = "관리자 문서 버전 PDF 열람", description = "활성 관리자가 미삭제 문서의 지정한 내용 판 PDF를 열람합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "해당 판의 PDF 원본",
                    content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE,
                            schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "206", description = "Range 요청의 PDF 일부",
                    content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE)),
            @ApiResponse(responseCode = "404", description = "NOT_FOUND: 접근 가능한 문서·내용 판·파일 없음",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "CONFLICT: PDF가 아닌 LINK 내용 판",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<Resource> adminVersionFile(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId,
            @PathVariable int contentRevision
    ) {
        return fileResponse(service.versionFile(user, documentId, contentRevision, null, true));
    }

    // 관리자의 삭제 확인 창에서 문서 제목·현재 판·근거 Q&A 수를 조회한다.
    @GetMapping("/api/admin/documents/{documentId}/deletion-context")
    @Operation(summary = "문서 삭제 확인 정보", description = "활성 관리자가 삭제 전 현재 내용 판과 비활성 포함 전체 근거 Q&A 수를 조회합니다.")
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 미삭제 문서 없음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<DocumentResponse.DeletionContext> deletionContext(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId
    ) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.deletionContext(user, documentId));
    }

    // 문서를 즉시 비노출 처리한 뒤 비동기 삭제 정리를 예약한다.
    @DeleteMapping("/api/admin/documents/{documentId}")
    @Operation(summary = "문서 삭제", description = """
            활성 관리자가 목록의 contentRevision을 전달해 문서를 삭제합니다.

            즉시 목록·열람·검색에서 제외하며 색인·파일 정리는 비동기로 수행합니다.
            삭제 목록의 cleanupPending과 indexError로 정리 결과를 확인합니다.
            """)
    @ApiResponse(responseCode = "202", description = "문서 비노출·삭제 정리 예약")
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 문서 없음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "CONFLICT: 현재 contentRevision과 불일치",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<Void> delete(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId,
            @Parameter(description = "목록에서 조회한 contentRevision", example = "1")
            @RequestParam int contentRevision
    ) {
        service.delete(user, documentId, contentRevision);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    // 색인 실패·원본 확인 또는 삭제 정리 실패 뒤 재처리를 예약한다.
    @PostMapping("/api/admin/documents/{documentId}/retry-index")
    @Operation(summary = "문서 색인·삭제 정리 재시도", description = "활성 관리자가 현재 문서의 재처리를 예약합니다.")
    @ApiResponse(responseCode = "202", description = "재처리 예약")
    @ApiResponse(responseCode = "404", description = "NOT_FOUND: 문서 없음",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "CONFLICT: 미삭제 LINK 문서는 색인 재시도 불가",
            content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    public ResponseEntity<Void> retry(
            @Parameter(hidden = true)
            @RequestAttribute(AuthenticationInterceptor.CURRENT_USER) AuthResponse.UserInfo user,
            @PathVariable String documentId
    ) {
        service.retryIndex(user, documentId);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    // PDF 응답은 공유 캐시를 막고 표시 이름을 안전하게 인코딩한다.
    private ResponseEntity<Resource> fileResponse(DocumentService.FileView file) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                        .filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(file.resource());
    }
}

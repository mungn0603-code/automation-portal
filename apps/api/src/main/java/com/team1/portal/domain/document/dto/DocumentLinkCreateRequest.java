package com.team1.portal.domain.document.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

public record DocumentLinkCreateRequest(
        @NotBlank
        @Size(max = 255)
        @Schema(description = "문서 제목. 미삭제 문서 사이에서 중복 불가")
        String title, // 문서 제목. 미삭제 문서 사이에서 중복 불가

        @NotNull
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "활성 문서 종류 ID")
        String documentTypeId, // 활성 문서 종류 ID

        @NotNull
        @Pattern(regexp = "ALL|SELECTED")
        @Schema(description = "ALL 전체 공개 또는 SELECTED 지정 사업 공개")
        String businessScope, // ALL 전체 공개 또는 SELECTED 지정 사업 공개

        @NotNull
        @Schema(description = "ALL이면 빈 목록, SELECTED이면 중복 없는 활성 사업 ID 1개 이상")
        List<@NotNull @Pattern(regexp = "[1-9][0-9]*") String> businessIds, // 공개 사업 ID

        @Schema(description = "시행일. 생략·null이면 미지정")
        LocalDate effectiveDate, // 시행일. 생략·null이면 미지정

        @NotBlank
        @Size(max = 2048)
        @Schema(description = "HTTP(S) 외부 문서 주소. 사용자 인증 정보 포함 불가", maxLength = 2048)
        String externalUrl // 외부 문서 주소. 서버에서 원문을 수집하지 않음
) {
    // PDF 등록과 같은 메타데이터 검증에 사용할 공통 입력을 만든다.
    public DocumentCreateRequest metadata() {
        return new DocumentCreateRequest(title, documentTypeId, businessScope, businessIds, effectiveDate);
    }
}

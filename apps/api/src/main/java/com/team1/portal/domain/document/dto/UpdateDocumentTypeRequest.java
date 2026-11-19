package com.team1.portal.domain.document.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record UpdateDocumentTypeRequest(
        @NotNull(message = "현재 버전은 필수입니다.")
        @PositiveOrZero
        @Schema(description = "목록 응답에서 확인한 현재 version", example = "0")
        Long version, // 다른 관리자의 변경을 덮어쓰지 않도록 확인할 버전

        @NotBlank(message = "이름을 입력해 주세요.")
        @Size(max = 100)
        @Schema(description = "앞뒤 공백 제거 후 1~100자. 숨긴 문서 종류도 같은 이름을 예약")
        String name, // 문서 종류 선택 목록과 관리 화면에 표시할 이름

        @NotNull(message = "표시 순서는 필수입니다.")
        @PositiveOrZero
        @Schema(description = "0 이상 표시 순서. 같으면 ID 오름차순", example = "0")
        Integer sortOrder, // 작은 값부터 표시

        @NotNull(message = "활성 여부는 필수입니다.")
        @Schema(description = "false면 문서 등록용 종류 선택 목록에서 숨김", example = "true")
        Boolean isActive // 기존 연결을 유지하는 표시 상태
) {
    // 문서 종류 이름의 앞뒤 공백을 제거한 뒤 검증한다.
    public UpdateDocumentTypeRequest {
        name = name == null ? null : name.strip();
    }

    // 관리 요청에서 지원하지 않는 속성은 저장 전에 거부한다.
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 문서 종류 설정 필드입니다.");
    }
}

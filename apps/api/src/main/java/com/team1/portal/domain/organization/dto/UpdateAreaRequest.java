package com.team1.portal.domain.organization.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record UpdateAreaRequest(
        @NotNull(message = "현재 버전은 필수입니다.")
        @PositiveOrZero
        @Schema(description = "목록 응답에서 확인한 현재 version", example = "0")
        Long version, // 다른 관리자의 변경을 덮어쓰지 않도록 확인할 버전

        @NotBlank(message = "이름을 입력해 주세요.")
        @Size(max = 100)
        @Schema(description = "앞뒤 공백 제거 후 1~100자. 숨긴 영역도 같은 이름을 예약")
        String name, // 영역 선택 목록과 관리 화면에 표시할 이름

        @NotNull(message = "표시 순서는 필수입니다.")
        @PositiveOrZero
        @Schema(description = "0 이상 표시 순서. 같으면 ID 오름차순", example = "0")
        Integer sortOrder, // 작은 값부터 표시

        @NotNull(message = "활성 여부는 필수입니다.")
        @Schema(description = "false면 등록용 영역 선택 목록에서 숨김", example = "true")
        Boolean isActive, // 기존 연결을 유지하는 표시 상태

        @NotNull(message = "다른 영역 열람 허용 여부는 필수입니다.")
        @Schema(description = "보는 담당자의 지정 영역을 기준으로 같은 배정 과정의 다른 영역 조회 허용", example = "false")
        Boolean allowCrossAreaView // 완료·메모·확인 권한은 추가하지 않음
) {
    // 영역 이름의 앞뒤 공백을 제거한 뒤 검증한다.
    public UpdateAreaRequest {
        name = name == null ? null : name.strip();
    }

    // 관리 요청에서 지원하지 않는 속성은 저장 전에 거부한다.
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 영역 설정 필드입니다.");
    }
}

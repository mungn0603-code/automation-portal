package com.team1.portal.domain.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

import java.util.Locale;

public record AssigneeCandidateQuery(
        @NotBlank(message = "사업 ID를 입력해 주세요.")
        @Pattern(regexp = "[1-9][0-9]*", message = "양의 정수 ID를 입력해 주세요.")
        @Schema(description = "신규 등록은 활성 사업 ID, 기존 과정은 해당 과정의 사업 ID", example = "1")
        String businessId, // 사업 선택 목록의 ID

        @NotBlank(message = "조직 ID를 입력해 주세요.")
        @Pattern(regexp = "[1-9][0-9]*", message = "양의 정수 ID를 입력해 주세요.")
        @Schema(description = "신규 등록은 활성 조직 ID, 기존 과정은 해당 과정의 조직 ID", example = "1")
        String orgUnitId, // 과정의 조직 조건

        @NotBlank(message = "영역 ID를 입력해 주세요.")
        @Pattern(regexp = "[1-9][0-9]*", message = "양의 정수 ID를 입력해 주세요.")
        @Schema(description = "배정할 활성 영역 ID", example = "1")
        String areaId, // 담당 영역 조건

        @Size(max = 100, message = "검색어는 100자 이하여야 합니다.")
        @Schema(description = "이름·이메일 부분 검색. 생략·공백이면 전체 후보", example = "user")
        String q, // 앞뒤 공백 제거 후 소문자로 변환할 검색어

        @Min(value = 0, message = "page는 0 이상이어야 합니다.")
        @Schema(description = "0부터 시작하는 페이지 번호. 조회 가능한 페이지 범위를 초과하면 400을 반환합니다.", defaultValue = "0", minimum = "0")
        Integer page, // 생략 시 첫 페이지

        @Min(value = 1, message = "size는 1 이상이어야 합니다.")
        @Max(value = 100, message = "size는 100 이하여야 합니다.")
        @Schema(description = "페이지당 후보 수", defaultValue = "20", minimum = "1", maximum = "100")
        Integer size, // 생략 시 20개

        @Schema(description = "기존 과정 배정 변경용 ID. 생략 시 관리자 신규 등록용 조회")
        String courseId // 기존 과정의 권한·사업·조직 조건을 검증할 ID
) {
    // 검색어와 선택 페이지 값의 기본값 정리
    public AssigneeCandidateQuery {
        q = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
    }
}

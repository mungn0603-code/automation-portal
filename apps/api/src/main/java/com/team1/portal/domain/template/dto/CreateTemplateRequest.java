package com.team1.portal.domain.template.dto;

import com.team1.portal.domain.template.entity.ReferenceType;
import jakarta.validation.constraints.*;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record CreateTemplateRequest(
        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "템플릿이 속한 사업 ID", example = "1")
        String businessId, // 템플릿이 속한 사업 ID

        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "업무 영역 ID", example = "1")
        String areaId, // 업무 영역 ID

        @NotBlank
        @Size(max = 100)
        @Schema(description = "사업 안에서 고유한 템플릿 키", example = "T1-TEST-001")
        String templateKey, // 사업 안에서 고유한 템플릿 키

        @NotBlank
        @Size(max = 255)
        @Schema(description = "생성할 할 일의 제목", example = "준비 서류 확인")
        String title, // 생성할 할 일의 제목

        @Size(max = 50)
        @Schema(description = "준비·진행 등 업무 단계", example = "준비")
        String phase, // 준비·진행 등 업무 단계

        @NotNull
        @Schema(description = "시작일·종료일·월 주기 종료일·상시 구분", example = "COURSE_START")
        ReferenceType referenceType, // 시작일·종료일·월 주기 종료일·상시 구분

        @Schema(description = "기준일에 더할 기본 달력 일수", example = "-7")
        Integer defaultOffsetDays, // 기준일에 더할 기본 달력 일수
        @Schema(description = "장기 과정에 우선 적용할 달력 일수", example = "-14")
        Integer longOffsetDays, // 장기 과정에 우선 적용할 달력 일수
        @Schema(description = "단기 과정에 우선 적용할 달력 일수", example = "-7")
        Integer shortOffsetDays, // 단기 과정에 우선 적용할 달력 일수
        @Schema(description = "업무 수행자 설명", example = "담당자")
        String performer, // 업무 수행자 설명
        @Schema(description = "업무에 사용하는 시스템 이름", example = "운영 시스템")
        String systemName, // 업무에 사용하는 시스템 이름
        @Schema(description = "화면에 보여줄 보조 문구", example = "과정 시작 7일 전")
        String displayText, // 화면에 보여줄 보조 문구
        @Schema(description = "리더 확인 필요 여부. 생략 시 false", example = "false", defaultValue = "false")
        Boolean requiresReview, // 리더 확인 필요 여부. 생략 시 false
        @Schema(description = "목록 표시 순서. 생략 시 0", example = "0", defaultValue = "0")
        Integer sortOrder, // 목록 표시 순서. 생략 시 0

        @Size(max = 0, message = "태그 연결은 아직 지원하지 않습니다.")
        @Schema(description = "연결할 태그 ID. 현재는 빈 배열·생략만 지원", example = "[]", defaultValue = "[]")
        List<String> tagIds, // 연결할 태그 ID. 현재는 빈 배열·생략만 지원

        @Size(max = 0, message = "문서 연결은 아직 지원하지 않습니다.")
        @Schema(description = "연결할 문서 ID. 현재는 빈 배열·생략만 지원", example = "[]", defaultValue = "[]")
        List<String> documentIds // 연결할 문서 ID. 현재는 빈 배열·생략만 지원
) {
    // 입력 문자열의 앞뒤 공백과 선택값의 빈 문자열 정리
    public CreateTemplateRequest {
        templateKey = normalize(templateKey);
        title = normalize(title);
        phase = normalize(phase);
        performer = normalize(performer);
        systemName = normalize(systemName);
        displayText = normalize(displayText);
    }

    // 빈 문자열은 null로 바꾸고 나머지는 앞뒤 공백 제거
    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}

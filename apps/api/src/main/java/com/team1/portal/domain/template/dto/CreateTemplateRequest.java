package com.team1.portal.domain.template.dto;

import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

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

        @Size(max = 100)
        @Schema(description = "같은 사업의 태그 ID, 최대 100개. 생략·null은 빈 목록", example = "[]", defaultValue = "[]")
        List<@NotNull @Pattern(regexp = "[1-9][0-9]*") String> tagIds, // 중복 없는 연결 태그 ID

        @Size(max = 100)
        @Schema(description = "연결 문서 ID, 최대 100개. 생략·null은 빈 목록", example = "[]", defaultValue = "[]")
        List<@NotNull @Pattern(regexp = "[1-9][0-9]*") String> documentIds // 같은 사업에 공개된 미삭제 문서 ID
) {
    // 입력 문자열의 앞뒤 공백과 선택값의 빈 문자열 정리
    public CreateTemplateRequest {
        tagIds = tagIds == null ? List.of() : tagIds.stream().toList();
        documentIds = documentIds == null ? List.of() : documentIds.stream().toList();
        templateKey = normalize(templateKey);
        title = normalize(title);
        phase = normalize(phase);
        performer = normalize(performer);
        systemName = normalize(systemName);
        displayText = normalize(displayText);
    }

    // 날짜 기준의 오프셋 조합과 상시 업무의 금지값 검사
    public void validateOffsets() {
        if (referenceType() == ReferenceType.ALWAYS) {
            if (defaultOffsetDays() != null
                    || longOffsetDays() != null
                    || shortOffsetDays() != null) {
                throw invalidOffset("referenceType", "상시 업무에는 오프셋을 지정할 수 없습니다.");
            }
            if (Boolean.TRUE.equals(requiresReview())) {
                throw invalidOffset("requiresReview", "상시 업무는 확인 대상이 아닙니다.");
            }
        } else if (defaultOffsetDays() == null
                && (longOffsetDays() == null || shortOffsetDays() == null)) {
            throw invalidOffset("defaultOffsetDays", "기본 오프셋 또는 장기·단기 오프셋을 모두 입력해 주세요.");
        }
    }

    // 오프셋 조합 오류를 해당 입력 필드에 연결
    private static BusinessException invalidOffset(String field, String message) {
        return new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message))
        );
    }

    // 빈 문자열은 null로 바꾸고 나머지는 앞뒤 공백 제거
    private static String normalize(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}

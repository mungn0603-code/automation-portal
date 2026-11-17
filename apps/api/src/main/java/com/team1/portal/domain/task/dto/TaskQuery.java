package com.team1.portal.domain.task.dto;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.util.List;

public record TaskQuery(
        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "조회할 사업 ID", example = "1")
        String businessId, // 접근 범위와 함께 적용할 사업 필터

        @Pattern(regexp = "mine|all")
        @Schema(description = "mine은 현재 배정 영역, all은 조회 가능한 전체 범위", defaultValue = "mine")
        String scope, // 생략 시 mine, all도 권한을 확대하지 않음

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "과정 ID. 생략 시 과정 필터 없음")
        String courseId, // 선택 과정 필터

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "업무 영역 ID. 생략 시 영역 필터 없음")
        String areaId, // 선택 영역 필터

        @Schema(description = "최종 마감일 범위 시작, 양끝 포함")
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        LocalDate dueDateFrom, // 생략 시 시작 제한 없음

        @Schema(description = "최종 마감일 범위 끝, 양끝 포함")
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        LocalDate dueDateTo, // 생략 시 종료 제한 없음

        @Pattern(regexp = "TODO|DONE|REVIEWED")
        @Schema(description = "할 일 상태. 생략 시 모든 상태")
        String status, // 선택 상태 필터

        @Min(0)
        @Schema(description = "0부터 시작하는 페이지. 조회 가능한 페이지 범위를 초과하면 400을 반환합니다.", defaultValue = "0")
        Integer page, // 생략 시 첫 페이지

        @Min(1)
        @Max(100)
        @Schema(description = "페이지당 항목 수, 1~100", defaultValue = "20")
        Integer size, // 생략 시 20개

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "업무에 저장된 태그 ID. 생략 시 태그 필터 없음")
        String tagId // 생성·반영 당시 태그로 필터
) {
    // 선택 범위와 페이지 기본값을 정규화
    public TaskQuery {
        scope = scope == null ? "mine" : scope;
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
    }

    // Bean Validation 이후 ID의 Long 범위와 날짜 필터의 순서 검사
    public void validateFilters() {
        if ((long) page * size > Integer.MAX_VALUE) {
            throw invalid("page", "조회 가능한 페이지 범위를 초과했습니다.");
        }
        validateId(businessId, "businessId", true);
        validateId(courseId, "courseId", false);
        validateId(areaId, "areaId", false);
        validateId(tagId, "tagId", false);
        if (dueDateFrom != null && dueDateTo != null && dueDateTo.isBefore(dueDateFrom)) {
            throw invalid("dueDateTo", "마감일 범위 끝은 시작보다 빠를 수 없습니다.");
        }
    }

    // 선택 ID 생략은 허용하고 전달된 값은 양의 Long으로 제한
    private static void validateId(String value, String field, boolean required) {
        if (value == null && !required) {
            return;
        }
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid(field, "양의 정수 ID를 입력해 주세요.");
        }
    }

    // 요청 필드 경로를 유지하는 공통 오류 생성
    private static BusinessException invalid(String field, String message) {
        return new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message))
        );
    }
}

package com.team1.portal.domain.audit.dto;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse.FieldError;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import java.time.Instant;
import java.util.List;

public record AuditLogQuery(
        @Pattern(regexp = "[A-Z][A-Z0-9_]{0,49}")
        String action, // 기록된 행위 코드, 생략 시 전체

        @Pattern(regexp = "[A-Z][A-Z0-9_]{0,49}")
        String targetType, // 기록된 대상 종류, 생략 시 전체

        @Positive
        Long targetId, // 대상 ID, 지정할 때 대상 종류도 필요

        Instant from, // 조회 시작 시각, 포함

        Instant to, // 조회 종료 시각, 제외

        @Min(0)
        Integer page, // 0부터 시작, 기본 0

        @Min(1)
        @Max(100)
        Integer size // 페이지 크기, 기본 20
) {
    // 페이지 기본값을 적용한다.
    public AuditLogQuery {
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
    }

    // 필드 조합과 시각 범위를 확인한다.
    public void validateFilters() {
        if (targetId != null && targetType == null) {
            throw invalid("targetType", "대상 ID와 함께 대상 종류를 지정해 주세요.");
        }
        if (from != null && to != null && !from.isBefore(to)) {
            throw invalid("to", "종료 시각은 시작 시각보다 뒤여야 합니다.");
        }
    }

    // 필터 입력 오류에 해당 필드를 표시한다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(new FieldError(field, message)));
    }
}

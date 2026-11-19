package com.team1.portal.domain.task.dto;

import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

import java.util.List;

public record TaskIssueQuery(
        @NotNull
        @Pattern(regexp = "[1-9][0-9]*")
        String businessId, // 조회할 사업, 비활성 사업 이력은 관리자 전용 경로만 허용

        @Pattern(regexp = "[1-9][0-9]*")
        String courseId, // 특정 과정만 조회, 생략 시 사업 내 전체

        TaskIssue.Type issueType, // 일정·템플릿 불일치, 생략 시 전체

        @Schema(defaultValue = "OPEN")
        State state, // OPEN 미해결·RESOLVED 해결·ALL 전체, 생략 시 OPEN

        @Min(0)
        @Schema(defaultValue = "0")
        Integer page, // 0부터 시작, 생략 시 0

        @Min(1)
        @Max(100)
        @Schema(defaultValue = "20")
        Integer size // 페이지 크기 1~100, 생략 시 20
) {
    public enum State {
        OPEN, RESOLVED, ALL
    }

    // 생략한 상태와 페이지 조건을 기본값으로 정규화한다.
    public TaskIssueQuery {
        state = state == null ? State.OPEN : state;
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
    }

    // DB ID와 페이지 시작 위치가 지원 범위를 벗어나지 않게 검사한다.
    public void validateFilters() {
        parseId(businessId, "businessId");
        if (courseId != null) {
            parseId(courseId, "courseId");
        }
        if ((long) page * size > Integer.MAX_VALUE) {
            throw invalid("page");
        }
    }

    // 경로와 필터 ID를 양의 Long 범위로 해석한다.
    public static long parseId(String value, String field) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid(field);
        }
    }

    // 오류가 발생한 입력 필드를 공통 응답에 보존한다.
    private static BusinessException invalid(String field) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, "조회 가능한 양의 ID와 페이지 범위를 확인해 주세요.")));
    }
}

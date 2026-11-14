package com.team1.portal.domain.user.dto;

import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

import java.util.List;
import java.util.Locale;

public record UserManagementQuery(
        @Schema(description = "현재 계정 상태, 생략 시 전체")
        UserStatus status, // 생략 시 승인 대기·활성·비활성 모두 조회

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "현재 소속 조직 ID, 생략 시 전체")
        String orgUnitId, // 현재 소속 조직 필터, 생략 시 전체

        @Schema(description = "현재 부여된 역할, 생략 시 전체")
        UserRoleType role, // 현재 역할 필터, 복수 역할도 사용자당 한 번 반환

        @Size(max = 100)
        @Schema(description = "이름·이메일 부분 검색, 공백 제거 후 최대 100자. %·_도 문자 그대로 검색")
        String q, // 이름·이메일 부분 검색, trim 후 최대 100자

        @Min(0)
        @Schema(description = "0부터 시작하는 페이지", defaultValue = "0")
        Integer page, // 생략 시 0

        @Min(1)
        @Max(100)
        @Schema(description = "페이지 크기, 1~100", defaultValue = "20")
        Integer size // 생략 시 20
) {
    // 검색어를 정규화하고 페이지 기본값을 적용한다.
    public UserManagementQuery {
        q = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
    }

    // 조직 ID와 조회 가능한 페이지 오프셋을 검사한다.
    public void validateFilters() {
        if (orgUnitId != null) {
            parseId(orgUnitId, "orgUnitId");
        }
        if ((long) page * size > Integer.MAX_VALUE) {
            throw invalid("page", "조회 가능한 페이지 범위를 초과했습니다.");
        }
    }

    // 사용자 관리의 경로·필터 ID를 양의 Long 범위로 해석한다.
    public static long parseId(String value, String field) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid(field, "양의 정수 ID를 입력해 주세요.");
        }
    }

    // 사용자 입력 필드를 유지한 검증 오류를 생성한다.
    private static BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }
}

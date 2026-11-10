package com.team1.portal.domain.nlp.dto;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

import java.util.List;

public record QuestionLogQuery(
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "선택 사업 ID. 생략하면 비활성 사업을 포함한 전체 사업 기록")
        String businessId, // 선택 필터. 없는 사업이면 빈 목록

        @Pattern(regexp = "answered|clarify|no_answer|pii_warning")
        @Schema(description = "질문 결과. 생략하면 전체 상태")
        String status, // NLP 결과 필터

        @Pattern(regexp = "QUESTION|CANDIDATE_SELECTED|NONE_SELECTED")
        @Schema(description = "요청 종류. 생략하면 질문과 두 선택 알림 모두 포함")
        String requestType, // 선택 알림을 새 질문으로 집계하지 않도록 구분

        @Schema(description = "답 없음 처리 여부. false는 미처리, true는 처리 완료, 생략하면 제한 없음")
        Boolean handled, // 지정하면 no_answer 기록의 처리 여부로 제한

        @Min(0)
        @Schema(description = "0부터 시작하는 페이지", defaultValue = "0")
        Integer page, // 생략 시 첫 페이지

        @Min(1)
        @Max(100)
        @Schema(description = "페이지당 기록 수, 1~100", defaultValue = "20")
        Integer size // 생략 시 20개
) {
    // 페이지 조건을 기존 목록 API와 같은 기본값으로 정규화한다.
    public QuestionLogQuery {
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
    }

    // 페이지 오프셋과 사업 ID의 숫자 범위를 검사한다.
    public void validateFilters() {
        if ((long) page * size > Integer.MAX_VALUE) {
            throw invalid("page", "조회 가능한 페이지 범위를 초과했습니다.");
        }
        if (businessId != null) {
            try {
                if (!businessId.matches("[1-9][0-9]*")) {
                    throw new NumberFormatException();
                }
                Long.parseLong(businessId);
            } catch (NumberFormatException exception) {
                throw invalid("businessId", "올바른 사업 ID를 입력해 주세요.");
            }
        }
    }

    // 내부 숫자 오류 대신 필드명과 고정 안내를 반환한다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }
}

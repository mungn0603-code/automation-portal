package com.team1.portal.domain.task.dto;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CompleteTaskRequestTest {
    private final UUID requestId = UUID.fromString("6fc59a9e-9d29-4f05-a9c4-791de664cc9f");

    // 메모를 정규화하고 빈 메모는 null로 통일
    @Test
    void normalizesCompletionMemo() {
        assertEquals("완료 메모", request(0L, " 완료 메모 ").memo());
        assertNull(request(0L, "   ").memo());
        assertNull(request(0L, null).memo());
    }


    // 버전·요청 UUID 필수와 음수 버전을 검증
    @Test
    void validatesRequiredFields() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertFalse(validator.validate(request(-1L, null)).isEmpty());
            assertFalse(validator.validate(request(null, null)).isEmpty());
            assertFalse(validator.validate(new CompleteTaskRequest(0L, null, null)).isEmpty());
        }
    }

    // 완료·확인·취소·일괄 확인은 공백 정규화 후 500자는 허용하고 501자는 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"complete", "review", "cancel", "bulkReview"})
    void validatesActionMemoBoundary(String action) {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertTrue(validator.validate(actionRequest(action, " " + "가".repeat(500) + " ")).isEmpty());
            assertFalse(validator.validate(actionRequest(action, "가".repeat(501))).isEmpty());
            assertTrue(validator.validate(actionRequest(action, null)).isEmpty());
        }
    }

    // 일반 처리 메모의 공통 경계 검증에 사용할 실제 요청을 구성한다.
    private Object actionRequest(String action, String memo) {
        return switch (action) {
            case "complete" -> request(0L, memo);
            case "review" -> new ReviewTaskRequest(0L, requestId, memo);
            case "cancel" -> new CancelTaskRequest(0L, requestId, "1", memo);
            case "bulkReview" -> new BulkReviewTaskRequest(List.of(
                    new BulkReviewTaskRequest.Item("1", 0L, requestId, memo)));
            default -> throw new IllegalArgumentException(action);
        };
    }

    // 동일 요청 ID로 버전과 메모를 달리하는 시험 입력 구성
    private CompleteTaskRequest request(Long version, String memo) {
        return new CompleteTaskRequest(version, requestId, memo);
    }
}

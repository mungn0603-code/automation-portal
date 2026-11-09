package com.team1.portal.domain.task.dto;

import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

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



    // 버전·요청 UUID 필수와 정규화 후 메모 2000자 경계를 검증
    @Test
    void validatesRequiredFieldsAndMemoBoundary() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertTrue(validator.validate(request(0L, " " + "가".repeat(2000) + " ")).isEmpty());
            assertFalse(validator.validate(request(0L, "가".repeat(2001))).isEmpty());
            assertFalse(validator.validate(request(-1L, null)).isEmpty());
            assertFalse(validator.validate(request(null, null)).isEmpty());
            assertFalse(validator.validate(new CompleteTaskRequest(0L, null, null)).isEmpty());
        }
    }

    // 동일 요청 ID로 버전과 메모를 달리하는 시험 입력 구성
    private CompleteTaskRequest request(Long version, String memo) {
        return new CompleteTaskRequest(version, requestId, memo);
    }
}

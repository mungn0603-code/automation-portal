package com.team1.portal.domain.task.entity;

import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.user.entity.UserRoleType;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TaskActionTest {
    private final UUID requestId = UUID.fromString("6fc59a9e-9d29-4f05-a9c4-791de664cc9f");
    private final Instant completedAt = Instant.parse("2026-11-06T03:00:00Z");

    // 메모를 정규화하고 빈 메모는 null로 통일
    @Test
    void normalizesCompletionMemo() {
        assertEquals("완료 메모", request(0L, " 완료 메모 ").memo());
        assertNull(request(0L, "   ").memo());
        assertNull(request(0L, null).memo());
    }

    // 실제 처리 역할·시각과 스냅샷·원래 요청 버전을 저장
    @Test
    void preservesCompletionMetadataAndOriginalVersion() {
        var action = new TaskAction(10L, 3L, UserRoleType.LEADER,
                request(4L, " 완료 "), "{\"title\":\"업무\"}", completedAt);
        assertEquals(10L, action.getTaskId());
        assertEquals(3L, action.getActorId());
        assertEquals(UserRoleType.LEADER, action.getActorRole());
        assertEquals("COMPLETE", action.getAction());
        assertEquals("완료", action.getMemo());
        assertEquals(requestId, action.getRequestId());
        assertEquals(4L, action.getRequestVersion());
        assertEquals(completedAt, action.getCreatedAt());
        assertEquals("{\"title\":\"업무\"}", action.getTaskSnapshot());
    }

    // 같은 UUID로 조회한 이력도 대상·처리자·버전·메모가 같아야 재전송으로 인정
    @Test
    void matchesOnlyIdenticalCompletionContent() {
        var action = new TaskAction(10L, 3L, UserRoleType.ASSIGNEE,
                request(4L, "완료"), "{}", completedAt);
        assertTrue(action.matchesCompletion(10L, 3L, request(4L, " 완료 ")));
        assertFalse(action.matchesCompletion(11L, 3L, request(4L, "완료")));
        assertFalse(action.matchesCompletion(10L, 4L, request(4L, "완료")));
        assertFalse(action.matchesCompletion(10L, 3L, request(5L, "완료")));
        assertFalse(action.matchesCompletion(10L, 3L, request(4L, "다른 메모")));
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

package com.team1.portal.domain.task.service;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TaskServiceSupportTest {
    // 허용 범위 양끝을 보존하고 잘못된 표현·범위 초과는 동일한 필드 오류로 반환
    @Test
    void validatesTaskIdFormatAndLongBoundaries() {
        assertEquals(1L, TaskServiceSupport.parseTaskId("1"));
        assertEquals(Long.MAX_VALUE, TaskServiceSupport.parseTaskId("9223372036854775807"));
        for (String value : Arrays.asList(null, "", "0", "-1", "+1", "01", " 1", "1 ",
                "1.0", "abc", "9223372036854775808")) {
            var error = assertThrows(BusinessException.class, () -> TaskServiceSupport.parseTaskId(value));
            assertEquals(ErrorCode.VALIDATION_ERROR, error.getErrorCode());
            assertEquals(List.of(new ErrorResponse.FieldError("taskId", "양의 정수 ID를 입력해 주세요.")),
                    error.getFieldErrors());
        }
    }

    // 중첩된 requestId 제약만 식별하고 다른 제약·제약명 없는 오류는 충돌로 오인하지 않음
    @Test
    void distinguishesNamedConstraintFromOtherIntegrityErrors() {
        String requestConstraint = "task_action_logs_request_id_key";
        var violation = new ConstraintViolationException("duplicate", new SQLException(), requestConstraint);
        var nested = new DataIntegrityViolationException("save", new RuntimeException("wrapped", violation));
        assertTrue(TaskServiceSupport.isConstraintViolation(nested, requestConstraint));
        assertFalse(TaskServiceSupport.isConstraintViolation(nested, "task_memos_request_id_key"));
        assertFalse(TaskServiceSupport.isConstraintViolation(
                new DataIntegrityViolationException("other integrity error"), requestConstraint));
        assertFalse(TaskServiceSupport.isConstraintViolation(new DataIntegrityViolationException("unnamed",
                new ConstraintViolationException("duplicate", new SQLException(), null)), requestConstraint));
    }
}

package com.team1.portal.domain.task.service;

import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;

final class TaskServiceSupport {
    // 업무 서비스에서 사용하는 정적 검증 도구의 인스턴스 생성 방지
    private TaskServiceSupport() {
    }

    // 양의 정수 업무 ID의 형식과 Long 범위를 검증해 기존 입력 오류로 변환
    static long parseTaskId(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new ErrorResponse.FieldError("taskId", "양의 정수 ID를 입력해 주세요.")));
        }
    }

    // 원인 예외에 지정된 DB 제약 위반이 있는지 확인해 다른 무결성 오류와 구분
    static boolean isConstraintViolation(
            DataIntegrityViolationException exception, // 저장 중 발생한 무결성 오류
            String constraintName // 충돌로 처리할 DB 제약 이름
    ) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation
                    && constraintName.equals(violation.getConstraintName())) {
                return true;
            }
        }
        return false;
    }
}

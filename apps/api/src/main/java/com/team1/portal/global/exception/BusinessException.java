package com.team1.portal.global.exception;

import lombok.Getter;

import java.io.Serial;
import java.util.List;

@Getter
public class BusinessException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    private final ErrorCode errorCode; // 어떤 오류인지 예외 처리기에 전달

    // 필드 오류는 HTTP 응답으로 변환하며 예외 객체를 Java 직렬화로 전송하지 않는다.
    @SuppressWarnings("serial")
    private final List<ErrorResponse.FieldError> fieldErrors;

    public BusinessException(ErrorCode errorCode) {
        this(errorCode, List.of());
    }

    public BusinessException(ErrorCode errorCode, List<ErrorResponse.FieldError> fieldErrors) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
        this.fieldErrors = List.copyOf(fieldErrors);
    }
}

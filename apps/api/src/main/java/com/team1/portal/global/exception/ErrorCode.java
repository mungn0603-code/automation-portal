package com.team1.portal.global.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
public enum ErrorCode {
    VALIDATION_ERROR( // name
            HttpStatus.BAD_REQUEST, // status
            "입력값을 확인해 주세요." // message
    ),

    UNAUTHENTICATED(
            HttpStatus.UNAUTHORIZED,
            "로그인이 필요합니다."
    ),

    INVALID_SERVICE_TOKEN(
            HttpStatus.UNAUTHORIZED,
            "유효한 서비스 토큰이 필요합니다."
    ),

    INVALID_CREDENTIALS(
            HttpStatus.UNAUTHORIZED,
            "이메일 또는 비밀번호를 확인해 주세요."
    ),

    APPROVAL_REQUIRED(
            HttpStatus.FORBIDDEN,
            "리더나 관리자의 승인을 기다리는 중입니다."
    ),

    ACCOUNT_INACTIVE(
            HttpStatus.FORBIDDEN,
            "사용이 중지된 계정입니다."
    ),

    TEST_LOGIN_DISABLED(
            HttpStatus.NOT_FOUND,
            "시험 로그인 기능을 사용할 수 없습니다."
    ),

    NLP_BAD_RESPONSE(
            HttpStatus.BAD_GATEWAY,
            "질문 서비스의 응답을 처리할 수 없습니다."
    ),

    NLP_UNAVAILABLE(
            HttpStatus.SERVICE_UNAVAILABLE,
            "질문 서비스에 연결할 수 없습니다. 잠시 후 다시 시도해 주세요."
    ),

    NLP_TIMEOUT(
            HttpStatus.GATEWAY_TIMEOUT,
            "질문 서비스의 응답 시간이 초과되었습니다."
    ),

    ORIGIN_NOT_ALLOWED(
            HttpStatus.FORBIDDEN,
            "허용되지 않은 요청 출처입니다."
    ),

    ACCESS_DENIED(
            HttpStatus.FORBIDDEN,
            "해당 작업을 수행할 권한이 없습니다."
    ),

    NOT_FOUND(
            HttpStatus.NOT_FOUND,
            "대상을 찾을 수 없습니다."
    ),

    CONFLICT(
            HttpStatus.CONFLICT,
            "이미 존재하거나 다른 요청으로 변경된 데이터입니다."
    ),

    INTERNAL_ERROR(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "서버 오류가 발생했습니다."
    );

    private final HttpStatus status; // HTTP 응답 상태
    private final String message; // 사용자에게 보여줄 안내 문구

    ErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }
}

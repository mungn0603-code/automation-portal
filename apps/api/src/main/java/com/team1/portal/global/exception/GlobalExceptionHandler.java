package com.team1.portal.global.exception;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;

@RestControllerAdvice // 컨트롤러에서 발생한 예외를 공통으로 처리
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // 업로드 크기 초과·잘못된 multipart도 내부 예외 대신 공통 파일 입력 오류로 반환
    @ExceptionHandler(org.springframework.web.multipart.MultipartException.class)
    public ResponseEntity<ErrorResponse> handleMultipartException(
            org.springframework.web.multipart.MultipartException exception
    ) {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                .body(new ErrorResponse(ErrorCode.VALIDATION_ERROR.name(),
                        ErrorCode.VALIDATION_ERROR.getMessage(),
                        List.of(new ErrorResponse.FieldError("file", "업로드 파일 형식과 크기 제한을 확인해 주세요."))));
    }

    // 숫자 쿼리 등 변환 실패도 필드 오류로 반환
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(
            MethodArgumentTypeMismatchException exception
    ) {
        return ResponseEntity
                .badRequest()
                .cacheControl(CacheControl.noStore())
                .body(
                        new ErrorResponse(
                                ErrorCode.VALIDATION_ERROR.name(),
                                ErrorCode.VALIDATION_ERROR.getMessage(),
                                List.of(
                                        new ErrorResponse.FieldError(
                                                exception.getName(),
                                                "입력 형식을 확인해 주세요."
                                        )
                                )
                        )
                );
    }

    // PDF 등 다른 응답 형식을 요청해도 업무 오류는 JSON과 원래 상태 코드로 반환한다.
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusinessException(
            BusinessException exception
    ) {
        ErrorCode errorCode = exception.getErrorCode();

        return ResponseEntity
                .status(errorCode.getStatus())
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .body(new ErrorResponse(
                        errorCode.name(),
                        errorCode.getMessage(),
                        exception.getFieldErrors()
                ));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidationException (
            MethodArgumentNotValidException exception
    ) {
        // @Valid 검증에서 실패한 필드와 안내 문구만 추출 (입력값 포함 x)
        var fieldErrors = exception.getBindingResult()
                .getFieldErrors()
                .stream()
                .map(error -> {
                    String message = "입력값을 확인해 주세요.";
                    if (error.isBindingFailure()) {
                        message = "입력 형식을 확인해 주세요.";
                    } else if (error.getDefaultMessage() != null) {
                        message = error.getDefaultMessage();
                    }
                    return new ErrorResponse.FieldError(error.getField(), message);
                })
                .toList();

        ErrorCode errorCode = ErrorCode.VALIDATION_ERROR;

        return ResponseEntity
                .status(errorCode.getStatus())
                .cacheControl(CacheControl.noStore())
                .body(new ErrorResponse(
                        errorCode.name(),
                        errorCode.getMessage(),
                        fieldErrors
                ));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleInvalidJsonException(
            HttpMessageNotReadableException exception
    ) {
        // JSON 문법 오류나 필수 요청 본문 누락
        ErrorCode errorCode = ErrorCode.VALIDATION_ERROR;

        return ResponseEntity
                .status(errorCode.getStatus())
                .cacheControl(CacheControl.noStore())
                .body(ErrorResponse.of(
                        errorCode.name(),
                        errorCode.getMessage()
                ));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpectedException(
            Exception exception
    ) {
        // Spring이 정한 HTTP 오류는 원래 상태 유지. 예: 지원하지 않는 메서드는 405
        if (exception instanceof org.springframework.web.ErrorResponse springError) { // Spring 제공 인터페이스와 이름 구분
            return ResponseEntity
                    .status(springError.getStatusCode())
                    .headers(springError.getHeaders())
                    .cacheControl(CacheControl.noStore())
                    .body(ErrorResponse.of(
                            "HTTP_" + springError.getStatusCode().value(),
                            "요청을 처리할 수 없습니다."
                    ));
        }

        // 그 외 예상하지 못한 오류는 내부 내용을 노출하지 않고 500으로 응답
        log.error("Unhandled exception", exception);
        ErrorCode errorCode = ErrorCode.INTERNAL_ERROR;

        return ResponseEntity
                .status(errorCode.getStatus())
                .cacheControl(CacheControl.noStore())
                .body(ErrorResponse.of(
                        errorCode.name(),
                        errorCode.getMessage()
                ));
    }
}

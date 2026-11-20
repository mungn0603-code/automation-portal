package com.team1.portal.global.exception;

import com.team1.portal.domain.auth.dto.TestLoginRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;

import java.util.List;
import java.util.stream.Stream;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class GlobalExceptionHandlerTest {
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        // DB·전체 서버 없이 테스트용 컨트롤러와 예외 처리기만 연결
        mockMvc = MockMvcBuilders
                .standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    // 비밀번호 불일치 예외가 401과 정해진 오류 코드로 응답되는지 확인
    @Test
    void businessExceptionReturns401() throws Exception {
        mockMvc.perform(get("/test/errors/credentials"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code")
                        .value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    // NLP 서비스 오류도 공통 상태·코드·빈 필드 오류와 저장 금지 헤더로 응답한다.
    @ParameterizedTest
    @CsvSource({"NLP_BAD_RESPONSE, 502", "NLP_UNAVAILABLE, 503", "NLP_TIMEOUT, 504"})
    void nlpFailuresUseCommonErrorResponse(String code, int httpStatus) throws Exception {
        mockMvc.perform(get("/test/errors/nlp/{code}", code))
                .andExpect(status().is(httpStatus))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").value(ErrorCode.valueOf(code).getMessage()))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    // 이메일 검증 실패 시 400과 필드 오류를 반환하고, 비밀번호는 응답에 포함하지 않음
    @Test
    void invalidInputReturns400WithoutPassword() throws Exception {
        mockMvc.perform(post("/test/errors/input")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "invalid-email",
                                  "password": "secret-for-test"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                // $는 JSON 최상위, [*]는 배열의 모든 항목. 필드 오류 중 email이 있는지 확인
                .andExpect(jsonPath("$.fieldErrors[*].field")
                        .value(hasItem("email")))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='email')].message")
                        .value(hasItem("이메일 형식을 확인해 주세요.")))
                .andExpect(content().string(
                        not(containsString("secret-for-test"))));
    }

    // 기본 필수 제약도 자연스러운 한국어와 기존 필드 오류 구조로 반환한다.
    @ParameterizedTest
    @MethodSource("requiredInputs")
    void requiredConstraintsUseReadableMessages(String body, String field, String message) throws Exception {
        mockMvc.perform(post("/test/errors/required").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field))
                .andExpect(jsonPath("$.fieldErrors[0].message").value(message));
    }

    // null·공백·빈 목록의 서로 다른 기본 제약 메시지를 확인한다.
    private static Stream<Arguments> requiredInputs() {
        return Stream.of(
                Arguments.of("""
                        {"number":null,"text":"값","items":["값"]}
                        """, "number", "필수값을 입력해 주세요."),
                Arguments.of("""
                        {"number":1,"text":" ","items":["값"]}
                        """, "text", "필수값을 입력해 주세요."),
                Arguments.of("""
                        {"number":1,"text":"값","items":[]}
                        """, "items", "하나 이상의 값을 입력해 주세요.")
        );
    }

    private record RequiredInput(
            @NotNull
            Integer number, // 값 누락 검증

            @NotBlank
            String text, // 문자열 공백 검증

            @NotEmpty
            List<String> items // 빈 목록 검증
    ) {
    }

    // JSON 문법이 잘못된 요청도 공통 오류 형식의 400으로 응답되는지 확인
    @Test
    void brokenJsonReturns400() throws Exception {
        mockMvc.perform(post("/test/errors/input")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    // 지원하지 않는 HTTP 메서드는 500으로 바뀌지 않고 405와 허용 메서드 안내 유지
    @Test
    void unsupportedMethodKeeps405AndAllowHeader() throws Exception {
        mockMvc.perform(put("/test/errors/input"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", containsString("POST")))
                .andExpect(jsonPath("$.code").value("HTTP_405"));
    }

    // 예상하지 못한 예외는 500으로 응답하되, 내부 예외 메시지는 노출하지 않음
    @Test
    void unexpectedExceptionReturns500WithoutInternalDetails()
            throws Exception {
        mockMvc.perform(get("/test/errors/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andExpect(content().string(
                        not(containsString("internal-detail-for-test"))));
    }

    // 예외 처리 검증용. 실제 API로 배포되지 않음
    @RestController
    static class TestController {

        // NLP 오류 코드가 실제 HTTP 응답에 적용되는지 확인하는 테스트 전용 경로
        @GetMapping("/test/errors/nlp/{code}")
        public void nlpFailure(@PathVariable("code") String code) {
            throw new BusinessException(ErrorCode.valueOf(code));
        }

        @GetMapping("/test/errors/credentials")
        public void credentials() {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }

        @PostMapping("/test/errors/input")
        public void input(@Valid @RequestBody TestLoginRequest request) {
        }

        // 기본 필수 제약의 메시지를 확인하는 테스트 전용 요청이다.
        @PostMapping("/test/errors/required")
        public void required(@Valid @RequestBody RequiredInput request) {
        }

        @GetMapping("/test/errors/unexpected")
        public void unexpected() {
            throw new IllegalStateException("internal-detail-for-test");
        }
    }


}

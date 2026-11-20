package com.team1.portal.domain.integration.interceptor;

import com.team1.portal.domain.integration.controller.CourseSummaryController;
import com.team1.portal.domain.integration.repository.IntegrationCallLogRepository;
import com.team1.portal.domain.integration.service.ApiClientService;
import com.team1.portal.domain.integration.service.CourseSummaryService;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.function.LongConsumer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class IntegrationCallLogInterceptorTest {

    // 인증에서 예외가 발생해도 응답 상태와 폐기 토큰의 발급 ID를 남기는지 확인한다.
    @Test
    void recordsRejectedRequestWithIdentifiedClient() throws Exception {
        Instant requestTime = Instant.parse("2026-11-20T00:00:00Z");
        var auth = mock(ApiClientService.class);
        var logs = mock(IntegrationCallLogRepository.class);
        doAnswer(invocation -> {
            invocation.getArgument(1, LongConsumer.class).accept(21L);
            throw new BusinessException(ErrorCode.INVALID_SERVICE_TOKEN);
        }).when(auth).authenticate(eq("Bearer revoked"), any(LongConsumer.class));
        var mvc = MockMvcBuilders.standaloneSetup(new CourseSummaryController(mock(CourseSummaryService.class)))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(
                        new IntegrationCallLogInterceptor(logs, Clock.fixed(requestTime, ZoneOffset.UTC)),
                        new IntegrationAuthenticationInterceptor(auth)
                )
                .build();

        mvc.perform(get("/api/integration/courses/{externalKey}/summary", "C-01")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer revoked"))
                .andExpect(status().isUnauthorized());

        verify(logs).insert(21L, requestTime.atOffset(ZoneOffset.UTC), "GET", "COURSE_DETAIL", 401);
    }
}

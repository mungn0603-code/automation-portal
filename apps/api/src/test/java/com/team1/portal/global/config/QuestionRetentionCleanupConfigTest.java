package com.team1.portal.global.config;

import com.team1.portal.domain.nlp.scheduling.QuestionRetentionCleanup;
import com.team1.portal.domain.nlp.service.QuestionRetentionService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QuestionRetentionCleanupConfigTest {
    // 기본 서버는 작업을 등록하고 명시적 비활성화·개발 시드 실행에서는 등록하지 않는다.
    @ParameterizedTest
    @CsvSource({"default, true, true", "default, false, false", "development-seed, true, false"})
    void registersCleanupOnlyForEnabledServers(String profile, boolean enabled, boolean expected) {
        var service = mock(QuestionRetentionService.class);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles(profile);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("cleanup-test", Map.of(
                    "portal.nlp.retention-cleanup.enabled", enabled,
                    "portal.nlp.retention-cleanup.initial-delay", "PT24H"
            )));
            context.registerBean(QuestionRetentionService.class, () -> service);
            context.register(QuestionRetentionCleanupConfig.class);
            context.refresh();

            assertEquals(expected, context.getBeansOfType(QuestionRetentionCleanup.class).size() == 1);
            verifyNoInteractions(service);
        }
    }

    // 빈 배치·부분 배치는 종료하고 가득 찬 배치만 대기 없이 이어서 실행한다.
    @ParameterizedTest
    @CsvSource({"0,0", "0,3", "1,0", "2,3"})
    void drainsFullBatchesUntilPartialBatch(int fullBatches, int finalCount) {
        var service = mock(QuestionRetentionService.class);
        var calls = new AtomicInteger();
        when(service.purgeBatch(7)).thenAnswer(invocation ->
                calls.incrementAndGet() <= fullBatches ? 7 : finalCount);

        new QuestionRetentionCleanup(service, 7).cleanUp();

        verify(service, times(fullBatches + 1)).purgeBatch(7);
        verifyNoMoreInteractions(service);
    }

    // 첫 배치나 후속 배치가 실패해도 현재 주기를 중단하고 다음 주기에 다시 실행한다.
    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void continuesSchedulingAfterBatchFailure(int failureAt) throws Exception {
        var service = mock(QuestionRetentionService.class);
        var calls = new AtomicInteger();
        var retried = new CountDownLatch(1);
        when(service.purgeBatch(7)).thenAnswer(invocation -> {
            int call = calls.incrementAndGet();
            if (call < failureAt) {
                return 7;
            }
            if (call == failureAt) {
                throw new IllegalStateException("정리 시험 실패");
            }
            retried.countDown();
            return 0;
        });
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("cleanup-test", Map.of(
                    "portal.nlp.retention-cleanup.delay", "PT0.02S",
                    "portal.nlp.retention-cleanup.initial-delay", "PT0S",
                    "portal.nlp.retention-cleanup.batch-size", 7
            )));
            context.registerBean(QuestionRetentionService.class, () -> service);
            context.register(QuestionRetentionCleanupConfig.class);
            context.refresh();

            assertTrue(retried.await(5, TimeUnit.SECONDS));
            verify(service, atLeast(failureAt + 1)).purgeBatch(7);
        }
    }
}

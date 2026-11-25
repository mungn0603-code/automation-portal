package com.team1.portal.global.config;

import com.team1.portal.domain.document.scheduling.DocumentIndexJob;
import com.team1.portal.domain.document.service.DocumentIndexService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.env.MapPropertySource;
import org.springframework.scheduling.TaskScheduler;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DocumentIndexConfigTest {
    // 일반 서버만 전송하며 비활성 설정·개발 시드·CI 일회성 기동에서는 작업 스레드를 만들지 않는다.
    @ParameterizedTest
    @CsvSource({
            "default,true,servlet,true",
            "default,false,servlet,false",
            "development-seed,true,servlet,false",
            "default,true,none,false",
            "default,true,NONE,false"
    })
    void registersOnlyForEnabledServers(
            String profile,
            boolean enabled,
            String webApplicationType,
            boolean expected
    ) {
        var service = mock(DocumentIndexService.class);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles(profile);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("sync-test", Map.of(
                    "portal.documents.index.enabled", enabled,
                    "spring.main.web-application-type", webApplicationType,
                    "portal.documents.index.initial-delay", "PT24H"
            )));
            context.registerBean(DocumentIndexService.class, () -> service);
            context.register(DocumentIndexConfig.class);
            context.refresh();
            assertEquals(expected, !context.getBeansOfType(DocumentIndexJob.class).isEmpty());
            if (!expected) {
                assertTrue(context.getBeansOfType(org.springframework.scheduling.TaskScheduler.class).isEmpty());
            }
            verifyNoInteractions(service);
        }
    }

    // 종료 상태 확인을 통과한 직후 종료해도 해당 작업을 기다리고, 예약된 작업은 시작하지 않는다.
    @Test
    void waitsForWorkAdmittedJustBeforeShutdownAndCancelsQueuedWork() throws Exception {
        var service = mock(DocumentIndexService.class);
        var passedClosingCheck = new CountDownLatch(1);
        var mayProcess = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var closing = new CountDownLatch(1);
        doAnswer(invocation -> {
            // 종료 상태 확인 직후, DB 작업을 시작하기 전에 실행을 멈춘다.
            passedClosingCheck.countDown();
            assertTrue(mayProcess.await(10, TimeUnit.SECONDS));
            finished.countDown();
            return null;
        }).when(service).process();

        try (var context = new AnnotationConfigApplicationContext();
             var executor = Executors.newSingleThreadExecutor()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("shutdown-test", Map.of(
                    "portal.documents.index.initial-delay", "PT24H"
            )));
            context.addApplicationListener(event -> {
                if (event instanceof ContextClosedEvent) {
                    closing.countDown();
                }
            });
            context.registerBean(DocumentIndexService.class, () -> service);
            context.register(DocumentIndexConfig.class);
            context.refresh();
            var job = context.getBean(DocumentIndexJob.class);
            var scheduler = context.getBean("documentIndexScheduler", TaskScheduler.class);

            scheduler.schedule(job::synchronize, Instant.now());
            assertTrue(passedClosingCheck.await(5, TimeUnit.SECONDS));
            var pending = scheduler.schedule(job::synchronize, Instant.now().plusSeconds(60));
            var shutdown = executor.submit(context::close);
            try {
                assertTrue(closing.await(5, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> shutdown.get(200, TimeUnit.MILLISECONDS));
            } finally {
                mayProcess.countDown();
            }

            shutdown.get(5, TimeUnit.SECONDS);
            assertEquals(0, finished.getCount());
            assertTrue(pending.isCancelled());
            verify(service, times(1)).process();
        }
    }
}

package com.team1.portal.global.config;

import com.team1.portal.domain.nlp.scheduling.NlpKnowledgeSyncJob;
import com.team1.portal.domain.nlp.service.NlpKnowledgeSyncService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NlpKnowledgeSyncConfigTest {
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
        var service = mock(NlpKnowledgeSyncService.class);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles(profile);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("sync-test", Map.of(
                    "portal.nlp.knowledge-sync.enabled", enabled,
                    "spring.main.web-application-type", webApplicationType,
                    "portal.nlp.knowledge-sync.initial-delay", "PT24H"
            )));
            context.registerBean(NlpKnowledgeSyncService.class, () -> service);
            context.register(NlpKnowledgeSyncConfig.class);
            context.refresh();
            assertEquals(expected, !context.getBeansOfType(NlpKnowledgeSyncJob.class).isEmpty());
            if (expected) {
                assertNotSame(context.getBean("taskScheduler"), context.getBean("nlpKnowledgeScheduler"));
            }
            if (!expected) {
                assertTrue(context.getBeansOfType(org.springframework.scheduling.TaskScheduler.class).isEmpty());
            }
            verifyNoInteractions(service);
        }
    }
}

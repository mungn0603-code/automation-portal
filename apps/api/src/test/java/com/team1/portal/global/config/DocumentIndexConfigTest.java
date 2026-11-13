package com.team1.portal.global.config;

import com.team1.portal.domain.document.scheduling.DocumentIndexJob;
import com.team1.portal.domain.document.service.DocumentIndexService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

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
}

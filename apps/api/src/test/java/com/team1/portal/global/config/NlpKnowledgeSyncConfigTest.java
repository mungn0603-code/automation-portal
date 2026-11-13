package com.team1.portal.global.config;

import com.team1.portal.domain.nlp.scheduling.NlpKnowledgeSyncJob;
import com.team1.portal.domain.document.service.DocumentIndexService;
import com.team1.portal.domain.nlp.service.NlpKnowledgeSyncService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NlpKnowledgeSyncConfigTest {
    // 동기화를 꺼도 일반 작업·문서 실행기는 분리하며 시드·비웹 실행에서는 등록하지 않는다.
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
                    "portal.nlp.knowledge-sync.initial-delay", "PT24H",
                    "portal.documents.index.initial-delay", "PT24H"
            )));
            context.registerBean(NlpKnowledgeSyncService.class, () -> service);
            var documentService = mock(DocumentIndexService.class);
            context.registerBean(DocumentIndexService.class, () -> documentService);
            context.register(SchedulingConfig.class, NlpKnowledgeSyncConfig.class, DocumentIndexConfig.class);
            context.refresh();
            assertEquals(expected, !context.getBeansOfType(NlpKnowledgeSyncJob.class).isEmpty());
            if (expected) {
                assertNotSame(context.getBean("taskScheduler"), context.getBean("nlpKnowledgeScheduler"));
            }
            boolean server = !"development-seed".equals(profile) && "servlet".equalsIgnoreCase(webApplicationType);
            if (server) {
                assertNotSame(context.getBean("taskScheduler"), context.getBean("documentIndexScheduler"));
            } else {
                assertTrue(context.getBeansOfType(org.springframework.scheduling.TaskScheduler.class).isEmpty());
            }
            verifyNoInteractions(service, documentService);
        }
    }
}

package com.team1.portal.global.config;

import com.team1.portal.domain.nlp.scheduling.NlpKnowledgeSyncJob;
import com.team1.portal.domain.nlp.service.NlpKnowledgeSyncService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Profile("!development-seed")
@ConditionalOnProperty(
        prefix = "portal.nlp.knowledge-sync",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
@ConditionalOnProperty(name = "spring.main.web-application-type", havingValue = "servlet", matchIfMissing = true)
public class NlpKnowledgeSyncConfig {
    // 다른 정기 작업은 NLP의 긴 외부 호출과 별도 스레드에서 실행한다.
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("portal-scheduled-");
        return scheduler;
    }

    // 질문 기록 정리·요청 처리 스레드와 분리한 단일 실행기를 사용한다.
    @Bean
    public ThreadPoolTaskScheduler nlpKnowledgeScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("nlp-knowledge-");
        return scheduler;
    }

    // 서버에서만 변경 알림·주기 복구를 등록하고 시드 실행에서는 외부 호출하지 않는다.
    @Bean
    public NlpKnowledgeSyncJob nlpKnowledgeSyncJob(
            NlpKnowledgeSyncService service,
            @Qualifier("nlpKnowledgeScheduler") ThreadPoolTaskScheduler nlpKnowledgeScheduler
    ) {
        return new NlpKnowledgeSyncJob(service, nlpKnowledgeScheduler);
    }
}

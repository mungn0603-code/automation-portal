package com.team1.portal.global.config;

import com.team1.portal.domain.document.scheduling.DocumentIndexJob;
import com.team1.portal.domain.document.service.DocumentIndexService;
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
        prefix = "portal.documents.index",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
@ConditionalOnProperty(name = "spring.main.web-application-type", havingValue = "servlet", matchIfMissing = true)
public class DocumentIndexConfig {
    // 질문 기록 정리·요청 처리 스레드와 분리한 단일 실행기를 사용한다.
    @Bean
    public ThreadPoolTaskScheduler documentIndexScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("document-index-");
        // 대기 중인 예약은 취소하고 실행 중인 작업은 Spring 종료 단계에서 기다린다.
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        return scheduler;
    }

    // 서버에서만 변경 알림·주기 복구를 등록하고 시드 실행에서는 외부 호출하지 않는다.
    @Bean
    public DocumentIndexJob documentIndexJob(
            DocumentIndexService service,
            @Qualifier("documentIndexScheduler") ThreadPoolTaskScheduler documentIndexScheduler
    ) {
        return new DocumentIndexJob(service, documentIndexScheduler);
    }
}

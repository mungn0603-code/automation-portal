package com.team1.portal.global.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Profile("!development-seed")
@ConditionalOnProperty(name = "spring.main.web-application-type", havingValue = "servlet", matchIfMissing = true)
public class SchedulingConfig {
    // 개별 NLP 작업의 활성화와 무관하게 일반 정기 작업의 실행기를 분리한다.
    @Bean
    public ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("portal-scheduled-");
        return scheduler;
    }

    // 특일 API의 네트워크 지연을 다른 정기 작업에서 분리한다.
    @Bean
    public ThreadPoolTaskScheduler specialDayScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("portal-special-day-");
        return scheduler;
    }
}

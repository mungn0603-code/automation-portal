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

    // 웹훅 응답이나 다수 수신자 발송이 기존 정기 작업을 지연시키지 않도록 실행기를 분리한다.
    @Bean
    public ThreadPoolTaskScheduler messengerScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("portal-messenger-");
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

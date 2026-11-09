package com.team1.portal.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

import java.time.Clock;
import java.time.ZoneId;
import java.util.Optional;

@Configuration
@EnableJpaAuditing(dateTimeProviderRef = "auditingDateTimeProvider")
public class TimeConfig {
    // 서버 실행 환경과 무관하게 업무 날짜는 한국 시간으로 계산
    @Bean
    public Clock businessClock() {
        return Clock.system(ZoneId.of("Asia/Seoul"));
    }

    // 엔티티 생성·수정 시각도 서비스와 같은 Clock으로 기록
    @Bean
    public DateTimeProvider auditingDateTimeProvider(Clock clock) {
        return () -> Optional.of(clock.instant());
    }
}

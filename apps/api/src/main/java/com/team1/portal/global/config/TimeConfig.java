package com.team1.portal.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

@Configuration
public class TimeConfig {
    // 서버 실행 환경과 무관하게 업무 날짜는 한국 시간으로 계산
    @Bean
    public Clock businessClock() {
        return Clock.system(ZoneId.of("Asia/Seoul"));
    }
}

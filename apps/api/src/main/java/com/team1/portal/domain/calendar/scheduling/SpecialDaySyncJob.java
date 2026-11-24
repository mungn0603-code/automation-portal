package com.team1.portal.domain.calendar.scheduling;

import com.team1.portal.domain.calendar.client.SpecialDayClient;
import com.team1.portal.domain.calendar.service.SpecialDaySyncService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneId;

@Component
@Slf4j
public class SpecialDaySyncJob {
    private final SpecialDayClient client;
    private final SpecialDaySyncService sync;
    private final Clock clock;
    private final String serviceKey;

    // 키가 설정된 배포에서만 공휴일 갱신을 요청한다.
    public SpecialDaySyncJob(
            SpecialDayClient client,
            SpecialDaySyncService sync,
            Clock clock,
            @Value("${SPECIAL_DAY_API_KEY:}") String serviceKey
    ) {
        this.client = client;
        this.sync = sync;
        this.clock = clock;
        this.serviceKey = serviceKey.strip();
    }

    // 기동 후 첫 실행과 이후 하루마다 현재 월부터 12개월 뒤까지 갱신한다.
    @Scheduled(scheduler = "specialDayScheduler", initialDelayString = "PT1M", fixedDelayString = "P1D")
    public void refresh() {
        if (serviceKey.isEmpty()) {
            return;
        }
        var current = YearMonth.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        for (int offset = 0; offset <= 12 && !Thread.currentThread().isInterrupted(); offset++) {
            var month = current.plusMonths(offset);
            try {
                var data = client.fetch(month, serviceKey);
                sync.replaceMonth(month, data);
            } catch (RuntimeException exception) {
                log.warn("특일 API 공휴일 갱신 실패: month={}, error={}",
                        month, exception.getClass().getSimpleName());
            }
        }
    }
}

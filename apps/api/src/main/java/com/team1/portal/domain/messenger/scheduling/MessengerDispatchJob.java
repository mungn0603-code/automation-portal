package com.team1.portal.domain.messenger.scheduling;

import com.team1.portal.domain.messenger.service.MessengerDispatchService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

@Component
public class MessengerDispatchJob {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final MessengerDispatchService dispatch;
    private final Clock clock;
    private final LocalTime sendAt;

    // 발송 자격을 판단하는 한국 시간과 일일 발송 시각을 설정한다.
    public MessengerDispatchJob(
            MessengerDispatchService dispatch,
            Clock clock,
            @Value("${portal.messenger.send-at:09:00}") String sendAt
    ) {
        this.dispatch = dispatch;
        this.clock = clock;
        this.sendAt = LocalTime.parse(sendAt);
    }

    // 기동 시점과 이후 매분 당일 발송만 시도한다. 발송권과 재시도 여부는 DB에서 확인한다.
    @Scheduled(scheduler = "messengerScheduler", fixedDelayString = "PT1M")
    public void sendDue() {
        var now = ZonedDateTime.now(clock.withZone(SEOUL));
        if (!now.toLocalTime().isBefore(sendAt)) {
            dispatch.dispatch(now.toLocalDate());
        }
    }
}

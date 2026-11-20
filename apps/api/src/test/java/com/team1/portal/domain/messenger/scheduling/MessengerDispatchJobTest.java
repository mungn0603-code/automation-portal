package com.team1.portal.domain.messenger.scheduling;

import com.team1.portal.domain.messenger.service.MessengerDispatchService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class MessengerDispatchJobTest {
    // 오전 9시 전에는 발송을 기다리고 정각이나 이후에 시작해도 당일 날짜만 넘긴다.
    @ParameterizedTest
    @CsvSource({
            "2026-11-19T23:59:59Z, 09:00, false",
            "2026-11-20T00:00:00Z, 09:00, true",
            "2026-11-20T06:00:00Z, 09:00, true",
            "2026-11-20T00:00:00Z, 10:00, false"
    })
    void checksScheduledTimeInSeoul(String instant, String sendAt, boolean due) {
        var service = mock(MessengerDispatchService.class);
        var clock = Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
        var job = new MessengerDispatchJob(service, clock, sendAt);

        job.sendDue();

        if (due) {
            verify(service).dispatch(LocalDate.of(2026, 11, 20));
            verifyNoMoreInteractions(service);
        } else {
            verifyNoInteractions(service);
        }
    }
}

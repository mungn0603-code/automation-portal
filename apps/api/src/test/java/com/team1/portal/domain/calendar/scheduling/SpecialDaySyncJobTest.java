package com.team1.portal.domain.calendar.scheduling;

import com.team1.portal.domain.calendar.client.SpecialDayClient;
import com.team1.portal.domain.calendar.service.SpecialDaySyncService;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SpecialDaySyncJobTest {
    private final SpecialDayClient client = mock(SpecialDayClient.class);
    private final SpecialDaySyncService sync = mock(SpecialDaySyncService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-31T16:00:00Z"), ZoneOffset.UTC);

    // 키 없이 기동한 환경에서는 외부 요청과 저장을 하지 않는다.
    @Test
    void skipsRefreshWithoutServiceKey() {
        new SpecialDaySyncJob(client, sync, clock, "").refresh();

        verifyNoInteractions(client, sync);
    }

    // 실패한 월은 저장하지 않고 이후 조회에 성공한 월을 계속 처리한다.
    @Test
    void preservesFailedMonthAndContinuesRefresh() {
        YearMonth first = YearMonth.of(2026, 11);
        when(client.fetch(first, "test-key")).thenThrow(new IllegalStateException("실패"));
        when(client.fetch(first.plusMonths(1), "test-key")).thenReturn(Map.of());

        new SpecialDaySyncJob(client, sync, clock, "test-key").refresh();

        verify(sync, never()).replaceMonth(eq(first), anyMap());
        verify(sync).replaceMonth(first.plusMonths(1), Map.of());
        verify(client).fetch(first.plusMonths(12), "test-key");
    }
}

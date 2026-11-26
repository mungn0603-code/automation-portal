package com.team1.portal.acceptance.custom.messenger;

import com.team1.portal.domain.messenger.client.MessengerWebhookClient;
import com.team1.portal.domain.messenger.client.MessengerWebhookClient.DeliveryResult;
import com.team1.portal.domain.messenger.repository.MessengerDeliveryRepository;
import com.team1.portal.domain.messenger.repository.MessengerDeliveryRepository.Claim;
import com.team1.portal.domain.messenger.repository.MessengerDeliveryRepository.Outcome;
import com.team1.portal.domain.messenger.scheduling.MessengerDispatchJob;
import com.team1.portal.domain.messenger.service.AssigneeDigestService;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.DeadlineStage;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.Digest;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.Entry;
import com.team1.portal.domain.messenger.service.MessengerDispatchService;
import com.team1.portal.domain.messenger.service.SupervisorDigestService;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.Digests;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@SpringJUnitConfig(classes = {MessengerDispatchService.class, MessengerDispatchJob.class,
        CustomMessengerDispatchTest.ClockConfig.class})
class CustomMessengerDispatchTest {
    private static final LocalDate DATE = LocalDate.of(2026, 11, 20);
    private static final Instant NOW = Instant.parse("2026-11-20T06:00:00Z");

    @MockitoBean
    private AssigneeDigestService assignees;

    @MockitoBean
    private SupervisorDigestService supervisors;

    @MockitoBean
    private MessengerDeliveryRepository deliveries;

    @MockitoBean
    private MessengerWebhookClient webhook;

    @Autowired
    private MessengerDispatchService dispatch;

    @Autowired
    private MessengerDispatchJob job;

    // 같은 날 같은 수신자에게 기한 지남 3건 + 임박 2건 - 메신저 알림 1통으로 묶어 발송
    @Test
    void T026_combinesFiveDeadlinesIntoOneMessage() {
        var claim = prepare(List.of(
                new Entry(1, "과정", "지난 A", DATE.minusDays(3), DeadlineStage.OVERDUE),
                new Entry(2, "과정", "지난 B", DATE.minusDays(2), DeadlineStage.OVERDUE),
                new Entry(3, "과정", "지난 C", DATE.minusDays(1), DeadlineStage.OVERDUE),
                new Entry(4, "과정", "임박 A", DATE, DeadlineStage.DUE_SOON),
                new Entry(5, "과정", "임박 B", DATE.plusDays(1), DeadlineStage.DUE_SOON)
        ));

        dispatch.dispatch(DATE);

        var message = ArgumentCaptor.forClass(String.class);
        verify(webhook).isEnabled();
        verify(webhook).send(message.capture());
        verifyNoMoreInteractions(webhook);
        assertThat(message.getValue()).contains(
                "담당 업무 (5건)",
                "🔴 과정 / 지난 A · " + DATE.minusDays(3) + " 기한 지남",
                "🔴 과정 / 지난 B · " + DATE.minusDays(2) + " 기한 지남",
                "🔴 과정 / 지난 C · " + DATE.minusDays(1) + " 기한 지남",
                "🟠 과정 / 임박 A · " + DATE + " 임박",
                "🟠 과정 / 임박 B · " + DATE.plusDays(1) + " 임박"
        );
        verify(deliveries).finish(claim, Outcome.SENT, NOW, null);
    }

    // 장비가 발송 시각에 꺼져 있다가 다시 켜짐 - 시작 시 놓친 발송을 바로 실행
    @Test
    void T028_sendsTodaysDigestOnFirstRunAfterScheduledTime() {
        var claim = prepare(List.of(new Entry(1, "과정", "오늘 업무", DATE, DeadlineStage.DUE_SOON)));

        job.sendDue();

        verify(assignees).collect(DATE);
        verify(webhook).send(anyString());
        verify(deliveries).finish(claim, Outcome.SENT, NOW, null);
        verifyNoMoreInteractions(assignees);
    }

    // 오후에 처음 실행한 서버가 처리할 오늘 수신자와 발송권을 준비한다.
    private Claim prepare(List<Entry> entries) {
        var claim = new Claim(DATE, 1, 1);
        when(webhook.isEnabled()).thenReturn(true);
        when(assignees.collect(DATE)).thenReturn(List.of(new Digest(1, "담당자", entries)));
        when(supervisors.collect(DATE)).thenReturn(new Digests(List.of(), List.of()));
        when(deliveries.claim(DATE, 1, NOW)).thenReturn(Optional.of(claim));
        when(webhook.send(anyString())).thenReturn(DeliveryResult.SENT);
        return claim;
    }

    @Configuration(proxyBeanMethods = false)
    @ComponentScan(
            basePackageClasses = MessengerDispatchService.class,
            useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(
                    type = FilterType.REGEX,
                    pattern = ".*\\.MessengerDigestFormatter"
            )
    )
    static class ClockConfig {
        // 시간대가 UTC인 시스템이 한국 시간 오후에 처음 켜지는 시각을 재현한다.
        @Bean
        Clock clock() {
            return Clock.fixed(NOW, ZoneOffset.UTC);
        }
    }
}

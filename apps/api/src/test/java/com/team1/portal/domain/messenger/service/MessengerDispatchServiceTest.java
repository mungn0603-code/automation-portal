package com.team1.portal.domain.messenger.service;

import com.team1.portal.domain.messenger.client.MessengerWebhookClient;
import com.team1.portal.domain.messenger.client.MessengerWebhookClient.DeliveryResult;
import com.team1.portal.domain.messenger.repository.MessengerDeliveryRepository;
import com.team1.portal.domain.messenger.repository.MessengerDeliveryRepository.Claim;
import com.team1.portal.domain.messenger.repository.MessengerDeliveryRepository.Outcome;
import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository.IssueNotice;
import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository.Recipient;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.DeadlineStage;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.Digest;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.Entry;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.Digests;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.LeaderDigest;
import com.team1.portal.domain.task.entity.TaskIssue.Type;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MessengerDispatchServiceTest {
    private static final LocalDate DATE = LocalDate.of(2026, 11, 20);
    private static final Instant NOW = Instant.parse("2026-11-20T00:00:00Z");

    private final AssigneeDigestService assignees = mock(AssigneeDigestService.class);
    private final SupervisorDigestService supervisors = mock(SupervisorDigestService.class);
    private final MessengerDeliveryRepository deliveries = mock(MessengerDeliveryRepository.class);
    private final MessengerWebhookClient webhook = mock(MessengerWebhookClient.class);
    private final MessengerDispatchService service = new MessengerDispatchService(
            assignees, supervisors, new MessengerDigestFormatter(),
            deliveries, webhook, Clock.fixed(NOW, ZoneOffset.UTC)
    );

    // 같은 사람이 담당자와 리더를 겸하면 역할별 내용이 들어간 한 통만 보내고 발송 완료를 기록한다.
    @Test
    void sendsOneMessageForRecipientWithMultipleRoles() {
        when(webhook.isEnabled()).thenReturn(true);
        var row = new Entry(5, "과정", "업무" + "가".repeat(100), DATE, DeadlineStage.DUE_SOON);
        when(assignees.collect(DATE)).thenReturn(List.of(new Digest(1, "수신자", Collections.nCopies(30, row))));
        when(supervisors.collect(DATE)).thenReturn(new Digests(
                List.of(new LeaderDigest(new Recipient(1, "수신자"), List.of(), List.of())), List.of()));
        var claim = new Claim(DATE, 1, 1);
        when(deliveries.claim(DATE, 1, NOW)).thenReturn(Optional.of(claim)).thenReturn(Optional.empty());
        when(webhook.send(anyString())).thenReturn(DeliveryResult.SENT);

        service.dispatch(DATE);
        service.dispatch(DATE);

        var message = ArgumentCaptor.forClass(String.class);
        verify(webhook).send(message.capture());
        assertThat(message.getValue()).contains("담당 업무 (30건)", "리더 과정 요약", "나머지는 포털에서")
                .hasSizeLessThanOrEqualTo(2000);
        verify(deliveries).finish(claim, Outcome.SENT, NOW, null);
    }

    // 마감 대상이 없는 수신자도 일정과 템플릿의 미해결 불일치를 한 통으로 받는다.
    @Test
    void sendsOpenIssuesEvenWithoutDeadlineTasks() {
        when(webhook.isEnabled()).thenReturn(true);
        when(supervisors.collect(DATE)).thenReturn(new Digests(List.of(), List.of()));
        var leader = new Recipient(2, "리더");
        when(supervisors.collectOpenIssues()).thenReturn(List.of(
                new IssueNotice(leader, 10, Type.SCHEDULE_MISMATCH, "과정", "업무 A"),
                new IssueNotice(leader, 11, Type.TEMPLATE_MISMATCH, "과정", "업무 B")
        ));
        var claim = new Claim(DATE, 2, 1);
        when(deliveries.claim(DATE, 2, NOW)).thenReturn(Optional.of(claim));
        when(webhook.send(anyString())).thenReturn(DeliveryResult.SENT);

        service.dispatch(DATE);

        var message = ArgumentCaptor.forClass(String.class);
        verify(webhook).send(message.capture());
        assertThat(message.getValue()).contains("완료 업무 확인 필요 (2건)",
                "업무 A · 일정 변경", "업무 B · 템플릿 변경");
        verify(deliveries).finish(claim, Outcome.SENT, NOW, null);
    }

    // 웹훅을 설정하지 않은 환경에서는 집계와 발송 기록을 만들지 않는다.
    @Test
    void doesNotCollectOrClaimWhenWebhookIsDisabled() {
        service.dispatch(DATE);

        verifyNoInteractions(assignees, supervisors, deliveries);
    }

    // 재시도 응답을 받은 시도는 다음 재시도 시각을 기록한다.
    @Test
    void schedulesRetryAfterRetryableFailure() {
        when(webhook.isEnabled()).thenReturn(true);
        when(assignees.collect(DATE)).thenReturn(List.of(new Digest(1, "수신자",
                List.of(new Entry(5, "과정", "업무", DATE, DeadlineStage.DUE_SOON)))));
        when(supervisors.collect(DATE)).thenReturn(new Digests(List.of(), List.of()));
        var claim = new Claim(DATE, 1, 1);
        when(deliveries.claim(DATE, 1, NOW)).thenReturn(Optional.of(claim));
        when(webhook.send(anyString())).thenReturn(DeliveryResult.RETRYABLE_FAILURE);

        service.dispatch(DATE);

        verify(deliveries).finish(claim, Outcome.RETRY, NOW, NOW.plusSeconds(60));
    }
}

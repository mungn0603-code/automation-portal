package com.team1.portal.acceptance.custom.messenger;

import com.team1.portal.domain.messenger.client.MessengerWebhookClient;
import com.team1.portal.domain.messenger.client.MessengerWebhookClient.DeliveryResult;
import com.team1.portal.domain.messenger.service.AssigneeDigestService;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.DeadlineStage;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.Digest;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.Entry;
import com.team1.portal.domain.messenger.service.MessengerDispatchService;
import com.team1.portal.domain.messenger.service.SupervisorDigestService;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.Digests;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = "spring.main.web-application-type=none")
class CustomMessengerDeduplicationTest {
    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MessengerDispatchService dispatch;

    @MockitoBean
    private AssigneeDigestService assignees;

    @MockitoBean
    private SupervisorDigestService supervisors;

    @MockitoBean
    private MessengerWebhookClient webhook;

    // 같은 대상·단계·수신자·날짜로 발송을 두 번 시도 - 두 번째는 발송하지 않음 (중복 방지)
    @Test
    void T027_persistedDeliveryPreventsSecondWebhookCall() {
        LocalDate date = LocalDate.of(2026, 11, 20);
        var user = users.saveAndFlush(new User(
                UUID.randomUUID() + "@example.com", "메신저 수신자", UserStatus.ACTIVE, null
        ));
        long recipientId = user.getId();
        try {
            when(webhook.isEnabled()).thenReturn(true);
            when(webhook.send(anyString())).thenReturn(DeliveryResult.SENT);
            when(assignees.collect(date)).thenReturn(List.of(new Digest(
                    recipientId, user.getName(), List.of(new Entry(1, "과정", "업무", date, DeadlineStage.DUE_SOON))
            )));
            when(supervisors.collect(date)).thenReturn(new Digests(List.of(), List.of()));

            dispatch.dispatch(date);
            dispatch.dispatch(date);

            verify(webhook).send(anyString());
            assertThat(jdbc.queryForObject("""
                    SELECT status FROM messenger_deliveries WHERE delivery_date = ? AND recipient_id = ?
                    """, String.class, date, recipientId)).isEqualTo("SENT");
        } finally {
            jdbc.update("DELETE FROM messenger_deliveries WHERE recipient_id = ?", recipientId);
            users.deleteById(recipientId);
        }
    }
}

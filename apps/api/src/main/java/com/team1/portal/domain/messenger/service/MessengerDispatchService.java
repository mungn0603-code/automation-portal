package com.team1.portal.domain.messenger.service;

import com.team1.portal.domain.messenger.client.MessengerWebhookClient;
import com.team1.portal.domain.messenger.repository.MessengerDeliveryRepository;
import com.team1.portal.domain.messenger.repository.MessengerDeliveryRepository.Outcome;
import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository.IssueNotice;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.Digest;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.AdminDigest;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.LeaderDigest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class MessengerDispatchService {
    private static final Duration RETRY_DELAY = Duration.ofMinutes(1);

    private final AssigneeDigestService assignees;
    private final SupervisorDigestService supervisors;
    private final MessengerDigestFormatter formatter;
    private final MessengerDeliveryRepository deliveries;
    private final MessengerWebhookClient webhook;
    private final Clock clock;

    // 각 역할의 내용을 같은 수신자 ID로 합치고 DB에서 실행권을 받은 경우에만 요청한다.
    public void dispatch(LocalDate date) {
        if (!webhook.isEnabled()) {
            return;
        }
        var recipients = collect(date);
        for (var entry : recipients.entrySet()) {
            var sections = entry.getValue();
            String message = formatter.format(
                    sections.name, date, sections.assignee, sections.leader, sections.admin, sections.issues
            );
            var claim = deliveries.claim(date, entry.getKey(), clock.instant());
            if (claim.isEmpty()) {
                continue;
            }
            Outcome outcome = switch (webhook.send(message)) {
                case SENT -> Outcome.SENT;
                case RETRYABLE_FAILURE -> Outcome.RETRY;
                case REJECTED -> Outcome.REJECTED;
                case UNCONFIRMED, DISABLED -> Outcome.UNCONFIRMED;
            };
            var finishedAt = clock.instant();
            deliveries.finish(claim.get(), outcome, finishedAt,
                    outcome == Outcome.RETRY ? finishedAt.plus(RETRY_DELAY) : null);
        }
    }

    // 역할마다 다른 이름의 집계라도 동일 계정은 한 번만 메시지를 만든다.
    private Map<Long, Sections> collect(LocalDate date) {
        var recipients = new LinkedHashMap<Long, Sections>();
        for (var digest : assignees.collect(date)) {
            recipients.computeIfAbsent(digest.recipientId(), ignored -> new Sections(digest.recipientName()))
                    .assignee = digest;
        }
        var supervision = supervisors.collect(date);
        for (var digest : supervision.leaders()) {
            var recipient = digest.recipient();
            recipients.computeIfAbsent(recipient.id(), ignored -> new Sections(recipient.name())).leader = digest;
        }
        for (var digest : supervision.admins()) {
            var recipient = digest.recipient();
            recipients.computeIfAbsent(recipient.id(), ignored -> new Sections(recipient.name())).admin = digest;
        }
        for (var issue : supervisors.collectOpenIssues()) {
            var recipient = issue.recipient();
            recipients.computeIfAbsent(recipient.id(), ignored -> new Sections(recipient.name())).issues.add(issue);
        }
        return recipients;
    }

    private static class Sections {
        private final String name;
        private final List<IssueNotice> issues = new ArrayList<>();
        private Digest assignee;
        private LeaderDigest leader;
        private AdminDigest admin;

        // 한 수신자 메시지에 들어갈 역할별 내용을 모은다.
        private Sections(String name) {
            this.name = name;
        }
    }
}

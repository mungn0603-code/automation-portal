package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.nlp.client.NlpKnowledgeClient;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeSyncRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.Set;

@Service
public class NlpKnowledgeSyncService {
    private static final Duration HEALTH_INTERVAL = Duration.ofMinutes(1);
    private static final Set<String> BLOCKING_ERRORS = Set.of(
            "INVALID_KNOWLEDGE", "UNAUTHORIZED", "STALE_REVISION", "BAD_RESPONSE"
    );

    private final NlpKnowledgeSyncRepository repository;
    private final NlpKnowledgeSnapshotService snapshots;
    private final NlpKnowledgeClient client;
    private final Clock clock;
    private final Duration lease;

    // health·교체 두 호출의 제한 시간을 포함하도록 실행권 만료 시간을 계산한다.
    public NlpKnowledgeSyncService(
            NlpKnowledgeSyncRepository repository, // 실행권과 반영 결과 저장소
            NlpKnowledgeSnapshotService snapshots, // 확정된 전체 지식 조회
            NlpKnowledgeClient client, // 전송·health 호출기
            Clock clock, // 재시도·만료 경계 기준 시계
            @Value("${portal.nlp.connect-timeout}") Duration connectTimeout,
            @Value("${portal.nlp.knowledge-read-timeout:30s}") Duration readTimeout
    ) {
        this.repository = repository;
        this.snapshots = snapshots;
        this.client = client;
        this.clock = clock;
        this.lease = connectTimeout.plus(readTimeout).multipliedBy(2).plusSeconds(30);
    }

    // 확정 원본만 보내고 HTTP 호출을 원본 저장·실행권 트랜잭션 밖에서 수행한다.
    public void synchronize() {
        var claim = repository.claim(clock.instant(), lease);
        if (claim == null) {
            return;
        }
        long revision = claim.revision();
        Long observedRevision = null;
        boolean observed = false;
        String status = "SYNCED";
        String error = null;
        int attempts = 0;
        boolean blocked = false;
        Duration delay = HEALTH_INTERVAL;
        try {
            var request = snapshots.snapshot();
            revision = request.revision();
            var health = client.health();
            observedRevision = health.kbRevision();
            observed = true;
            if (observedRevision != null && observedRevision > revision) {
                throw new NlpKnowledgeClient.Failure(NlpKnowledgeClient.FailureKind.STALE_REVISION);
            }
            if (observedRevision == null || observedRevision < revision) {
                if (revision == claim.revision() && claim.error() != null && BLOCKING_ERRORS.contains(claim.error())) {
                    blocked = true;
                    status = "FAILED";
                    error = claim.error();
                    attempts = claim.attempts();
                } else {
                    client.replace(request);
                    observedRevision = revision;
                }
            }
        } catch (NlpKnowledgeSnapshotService.InvalidKnowledgeException exception) {
            error = "INVALID_KNOWLEDGE";
            status = "FAILED";
        } catch (NlpKnowledgeClient.Failure exception) {
            error = exception.kind().name();
            status = exception.kind() == NlpKnowledgeClient.FailureKind.RETRYABLE ? "RETRYING" : "FAILED";
        } catch (RuntimeException exception) {
            // DB·조립 장애의 원문을 상태나 로그에 남기지 않고 다음 복구 주기에 재확인한다.
            error = "INTERNAL_ERROR";
            status = "RETRYING";
        }
        // 확인 장애가 발생해도 기존의 자동 전송 중단 사유를 해제하지 않는다.
        if ("RETRYING".equals(status) && revision == claim.revision()
                && claim.error() != null && BLOCKING_ERRORS.contains(claim.error())) {
            blocked = true;
            status = "FAILED";
            error = claim.error();
            attempts = claim.attempts();
        }
        if (error != null && !blocked) {
            int previous = revision == claim.revision() ? claim.attempts() : 0;
            attempts = previous == Integer.MAX_VALUE ? previous : previous + 1;
        }
        if ("RETRYING".equals(status)) {
            delay = switch (attempts) {
                case 1 -> Duration.ofSeconds(1);
                case 2 -> Duration.ofSeconds(5);
                case 3 -> Duration.ofSeconds(30);
                default -> HEALTH_INTERVAL;
            };
        }
        repository.finish(
                claim, revision, observedRevision, observed, status, attempts, error,
                clock.instant(), delay
        );
    }
}

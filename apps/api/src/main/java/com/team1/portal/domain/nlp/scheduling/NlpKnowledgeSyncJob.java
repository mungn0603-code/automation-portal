package com.team1.portal.domain.nlp.scheduling;

import com.team1.portal.domain.nlp.event.NlpKnowledgeChanged;
import com.team1.portal.domain.nlp.service.NlpKnowledgeSyncService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
public class NlpKnowledgeSyncJob {
    private final NlpKnowledgeSyncService service;
    private final TaskScheduler scheduler;
    private final AtomicBoolean queued = new AtomicBoolean();

    // 원본 저장 응답과 분리한 전용 실행기에 반영 작업을 전달한다.
    public NlpKnowledgeSyncJob(NlpKnowledgeSyncService service, TaskScheduler scheduler) {
        this.service = service;
        this.scheduler = scheduler;
    }

    // 롤백한 변경은 보내지 않고 같은 시점의 여러 변경 알림은 하나로 합친다.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void changed(NlpKnowledgeChanged event) {
        if (!queued.compareAndSet(false, true)) {
            return;
        }
        try {
            scheduler.schedule(() -> {
                try {
                    synchronize();
                } finally {
                    queued.set(false);
                }
            }, java.time.Instant.now());
        } catch (TaskRejectedException exception) {
            // 종료 중 전달하지 못한 알림은 DB 대기 상태로 남아 다음 시작에서 복구한다.
            queued.set(false);
        }
    }

    // 시작 직후·알림 유실·재시도·NLP 재시작을 DB에 남은 실행 시각 기준으로 복구한다.
    @Scheduled(
            scheduler = "nlpKnowledgeScheduler",
            fixedDelayString = "${portal.nlp.knowledge-sync.delay:PT1S}",
            initialDelayString = "${portal.nlp.knowledge-sync.initial-delay:PT1S}"
    )
    public void synchronize() {
        try {
            service.synchronize();
        } catch (RuntimeException exception) {
            log.warn("NLP knowledge synchronization could not persist its result");
        }
    }
}

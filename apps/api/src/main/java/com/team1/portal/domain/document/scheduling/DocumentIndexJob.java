package com.team1.portal.domain.document.scheduling;

import com.team1.portal.domain.document.event.DocumentIndexRequested;
import com.team1.portal.domain.document.service.DocumentIndexService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
public class DocumentIndexJob {
    private final DocumentIndexService service;
    private final TaskScheduler scheduler;
    private final AtomicBoolean queued = new AtomicBoolean();
    private volatile boolean closing;

    // 원본 저장 응답과 분리한 전용 실행기에 반영 작업을 전달한다.
    public DocumentIndexJob(DocumentIndexService service, TaskScheduler scheduler) {
        this.service = service;
        this.scheduler = scheduler;
    }

    // 종료 신호 이후에는 대기 작업을 가져오지 않고 다음 기동에서 처리한다.
    @EventListener(ContextClosedEvent.class)
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public void stopTakingWork() {
        closing = true;
    }

    // 롤백한 변경은 보내지 않고 같은 시점의 여러 변경 알림은 하나로 합친다.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void changed(DocumentIndexRequested event) {
        if (closing || !queued.compareAndSet(false, true)) {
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

    // 시작·알림 유실·임대 만료 뒤 미완료 작업을 DB의 다음 실행 시각 기준으로 복구한다.
    @Scheduled(
            scheduler = "documentIndexScheduler",
            fixedDelayString = "${portal.documents.index.delay:PT1S}",
            initialDelayString = "${portal.documents.index.initial-delay:PT1S}"
    )
    public void synchronize() {
        if (closing) {
            return;
        }
        try {
            service.process();
        } catch (RuntimeException exception) {
            log.warn("Document index job could not persist its result");
        }
    }
}

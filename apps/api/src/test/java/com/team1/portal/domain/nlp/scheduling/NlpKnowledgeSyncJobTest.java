package com.team1.portal.domain.nlp.scheduling;

import com.team1.portal.domain.nlp.event.NlpKnowledgeChanged;
import com.team1.portal.domain.nlp.service.NlpKnowledgeSyncService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionalEventListenerFactory;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.Serial;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NlpKnowledgeSyncJobTest {
    // 커밋 전에는 예약하지 않고 롤백은 무시하며 연속 변경 알림은 실행 한 건으로 합친다.
    @Test
    void dispatchesOnlyCommittedChangesAndCoalescesNotifications() {
        var service = mock(NlpKnowledgeSyncService.class);
        var scheduler = mock(TaskScheduler.class);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(TransactionalEventListenerFactory.class);
            context.registerBean(NlpKnowledgeSyncJob.class, () -> new NlpKnowledgeSyncJob(service, scheduler));
            context.refresh();
            var transactions = new TransactionTemplate(new TestTransactionManager());
            transactions.executeWithoutResult(status -> {
                context.publishEvent(new NlpKnowledgeChanged(12));
                verifyNoInteractions(scheduler, service);
                status.setRollbackOnly();
            });
            verifyNoInteractions(scheduler, service);
            transactions.executeWithoutResult(status -> {
                context.publishEvent(new NlpKnowledgeChanged(13));
                context.publishEvent(new NlpKnowledgeChanged(14));
                verifyNoInteractions(scheduler, service);
            });
            var task = ArgumentCaptor.forClass(Runnable.class);
            verify(scheduler).schedule(task.capture(), any(Instant.class));
            task.getValue().run();
            verify(service).synchronize();

            transactions.executeWithoutResult(status -> context.publishEvent(new NlpKnowledgeChanged(15)));
            verify(scheduler, times(2)).schedule(any(Runnable.class), any(Instant.class));
        }
    }

    // 상태 저장에 실패해도 다음 정기 실행은 계속한다.
    @Test
    void keepsNextRunAvailableAfterFailure() {
        var service = mock(NlpKnowledgeSyncService.class);
        doThrow(new IllegalStateException("sensitive-data")).doNothing().when(service).synchronize();
        var job = new NlpKnowledgeSyncJob(service, mock(TaskScheduler.class));
        assertDoesNotThrow(job::synchronize);
        assertDoesNotThrow(job::synchronize);
        verify(service, times(2)).synchronize();
    }

    // 종료 중 예약이 거절돼도 원본 저장 응답에 전파하지 않고 다음 알림을 받을 수 있다.
    @Test
    void releasesNotificationGateAfterSchedulerRejection() {
        var scheduler = mock(TaskScheduler.class);
        when(scheduler.schedule(any(Runnable.class), any(Instant.class)))
                .thenThrow(new org.springframework.core.task.TaskRejectedException("stopping"))
                .thenReturn(null);
        var service = mock(NlpKnowledgeSyncService.class);
        var job = new NlpKnowledgeSyncJob(service, scheduler);
        assertDoesNotThrow(() -> job.changed(new NlpKnowledgeChanged(12)));
        assertDoesNotThrow(() -> job.changed(new NlpKnowledgeChanged(13)));
        verify(scheduler, times(2)).schedule(any(Runnable.class), any(Instant.class));
        verifyNoInteractions(service);
    }

    private static class TestTransactionManager extends AbstractPlatformTransactionManager {
        @Serial
        private static final long serialVersionUID = 1L;

        // DB 없이 Spring의 실제 커밋·롤백 이벤트 생명주기를 검증할 트랜잭션을 만든다.
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        // 자원 연결 없이 트랜잭션 동기화만 시작한다.
        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        // 커밋 후 알림은 상위 트랜잭션 관리자가 처리한다.
        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        // 롤백 시 알림 제외는 상위 트랜잭션 관리자가 처리한다.
        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}

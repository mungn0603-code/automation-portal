package com.team1.portal.global.seed;

import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.Serial;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DevelopmentSeedServiceTest {
    private final ReferenceSeedService references = mock(ReferenceSeedService.class);
    private final CourseSeedService courses = mock(CourseSeedService.class);
    private final NlpSeedService nlp = mock(NlpSeedService.class);
    private final DevelopmentSeedService service = new DevelopmentSeedService(references, courses, nlp);

    // 기준 데이터가 먼저 입력된 뒤 그 ID·휴일을 사용하는 과정 생성 수행
    @Test
    void appliesSeedsInOrder() {
        var referenceResult = new ReferenceSeedService.Result(
                List.of(1L), 0, List.of(2L), List.of(3L), List.of(4L), 41
        );
        when(references.apply(ReferenceSeedCsv.businesses(), ReferenceSeedCsv.holidays()))
                .thenReturn(referenceResult);

        var result = service.apply();

        var order = inOrder(references, courses, nlp);
        order.verify(references).apply(ReferenceSeedCsv.businesses(), ReferenceSeedCsv.holidays());
        order.verify(courses).apply(CourseSeedCsv.templates(), CourseSeedCsv.courses(), CourseSeedCsv.logs());
        order.verify(nlp).apply();
        assertEquals(referenceResult, result.references());
    }

    // 기준 데이터 입력 실패 시 과정 입력은 실행하지 않음
    @Test
    void stopsAfterReferenceFailure() {
        when(references.apply(anyList(), anyList())).thenThrow(new IllegalStateException("기준 데이터 입력 실패"));
        assertThrows(IllegalStateException.class, service::apply);
        verifyNoInteractions(courses);
    }

    // 과정 입력 실패도 앞선 기준 데이터와 같은 트랜잭션의 롤백으로 연결
    @Test
    void requestsRollbackWhenCourseSeedFails() {
        var manager = new RecordingTransactionManager();
        var factory = new ProxyFactory(service);
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(manager);
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        factory.addAdvice(interceptor);
        var proxy = (DevelopmentSeedService) factory.getProxy();
        when(references.apply(anyList(), anyList())).thenAnswer(invocation -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        });
        when(courses.apply(anyList(), anyList(), anyList()))
                .thenThrow(new IllegalStateException("과정 입력 실패"));

        assertThrows(IllegalStateException.class, proxy::apply);

        assertTrue(manager.rolledBack);
        assertFalse(manager.committed);
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
    }

    // 프로그램 인자를 잘못 전달하면 DB 기동 전에 거부
    @Test
    void rejectsExtraCommandArguments() {
        assertThrows(IllegalArgumentException.class,
                () -> DevelopmentSeedCommand.main(new String[]{"one", "two"}));
    }

    private static class RecordingTransactionManager extends AbstractPlatformTransactionManager {
        @Serial
        private static final long serialVersionUID = 1L;

        private boolean committed;
        private boolean rolledBack;

        // 실제 DB 없이 트랜잭션 경계 확인에 사용할 객체 생성
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        // 테스트용 트랜잭션은 별도 자원 초기화 불필요
        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        // 정상 종료 시 커밋 호출 여부 기록
        @Override
        protected void doCommit(DefaultTransactionStatus status) {
            committed = true;
        }

        // 실패 시 롤백 호출 여부 기록
        @Override
        protected void doRollback(DefaultTransactionStatus status) {
            rolledBack = true;
        }
    }
}

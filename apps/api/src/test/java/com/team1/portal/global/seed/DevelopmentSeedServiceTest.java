package com.team1.portal.global.seed;

import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DevelopmentSeedServiceTest {
    private final BusinessSeedService businesses = mock(BusinessSeedService.class);
    private final LoginSeedService login = mock(LoginSeedService.class);
    private final DevelopmentSeedService service = new DevelopmentSeedService(businesses, login);
    private final List<BusinessSeedCsv.Row> rows = List.of(new BusinessSeedCsv.Row("사업 1", 1, true));

    // 사업을 먼저 넣은 뒤 로그인용 조직·영역·사용자 입력을 호출
    @Test
    void appliesSeedsInOrder() {
        var businessResult = new BusinessSeedService.Result(List.of(1L), 0);
        var loginResult = new LoginSeedService.SeedResult(List.of(2L), List.of(3L), List.of(4L));
        when(businesses.apply(rows)).thenReturn(businessResult);
        when(login.apply()).thenReturn(loginResult);

        var result = service.apply(rows);

        var order = inOrder(businesses, login);
        order.verify(businesses).apply(rows);
        order.verify(login).apply();
        assertEquals(businessResult, result.businesses());
        assertEquals(loginResult, result.login());
    }

    // 앞 단계가 실패하면 후속 입력을 실행하지 않음
    @Test
    void stopsAfterBusinessFailure() {
        when(businesses.apply(rows)).thenThrow(new IllegalStateException("사업 입력 실패"));
        assertThrows(IllegalStateException.class, () -> service.apply(rows));
        verifyNoInteractions(login);
    }

    // Spring 트랜잭션 경계 안에서 두 단계를 호출하고 후속 실패 시 롤백 요청
    @Test
    void requestsRollbackWhenLoginSeedFails() {
        var manager = new RecordingTransactionManager();
        var factory = new ProxyFactory(service);
        var interceptor = new TransactionInterceptor();
        interceptor.setTransactionManager(manager);
        interceptor.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        factory.addAdvice(interceptor);
        var proxy = (DevelopmentSeedService) factory.getProxy();
        when(businesses.apply(rows)).thenAnswer(invocation -> {
            assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
            return new BusinessSeedService.Result(List.of(1L), 0);
        });
        when(login.apply()).thenThrow(new IllegalStateException("사용자 입력 실패"));

        assertThrows(IllegalStateException.class, () -> proxy.apply(rows));

        assertTrue(manager.rolledBack);
        assertFalse(manager.committed);
        assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
    }

    private static class RecordingTransactionManager extends AbstractPlatformTransactionManager {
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

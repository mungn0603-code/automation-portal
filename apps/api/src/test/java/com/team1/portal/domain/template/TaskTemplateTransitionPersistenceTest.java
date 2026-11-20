package com.team1.portal.domain.template;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.global.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

@SpringBootTest
class TaskTemplateTransitionPersistenceTest extends TemplatePersistenceSupport {
    @Autowired
    private PlatformTransactionManager transactions;

    @MockitoSpyBean
    private AuditLogRepository audits;

    // 업무·불일치가 flush된 뒤 감사 저장이 실패해도 변경 전체를 되돌린다.
    @Test
    void rollsBackTransitionWhenFinalAuditFails() {
        var transaction = new TransactionTemplate(transactions);
        var fixture = transaction.execute(status -> prepare());
        assertNotNull(fixture);
        try {
            doAnswer(invocation -> {
                assertEquals(6L, countCurrentReference(fixture, ReferenceType.MONTH_END));
                assertEquals(1L, countIssues(fixture));
                throw new IllegalStateException("전환 감사 실패 검증");
            }).when(audits).saveAndFlush(argThat(audit -> audit != null
                    && "TEMPLATE_UPDATE".equals(audit.getAction())
                    && audit.getTargetId().equals(fixture.templateId())));
            assertThrows(IllegalStateException.class, () -> service.update(fixture.data().actor(),
                    Long.toString(fixture.templateId()), request(patch(ReferenceType.MONTH_END))));
            transaction.executeWithoutResult(status -> {
                var template = em.find(TaskTemplate.class, fixture.templateId());
                assertEquals(ReferenceType.COURSE_START, template.getReferenceType());
                assertEquals(0, template.getVersion());
                assertEquals(1, template.getRevision());
                assertEquals(0L, countCurrentReference(fixture, ReferenceType.MONTH_END));
                assertEquals(2L, countCurrentReference(fixture, ReferenceType.COURSE_START));
                assertEquals(0L, countIssues(fixture));
                assertEquals(0L, auditCount(fixture.templateId()));
                assertOriginalCompletion(fixture);
                var pending = em.find(Task.class, fixture.pendingId());
                assertEquals("TODO", pending.getStatus());
                assertFalse(pending.isSuperseded());
            });
        } finally {
            reset(audits);
            transaction.executeWithoutResult(status -> cleanup(fixture));
        }
    }

    // 같은 version의 서로 다른 전환 요청은 하나만 커밋하고 나머지는 충돌로 끝난다.
    @Test
    void serializesCompetingTransitionsForTheSameVersion() throws Exception {
        var transaction = new TransactionTemplate(transactions);
        var fixture = transaction.execute(status -> prepare());
        assertNotNull(fixture);
        try {
            var start = new CountDownLatch(1);
            List<String> outcomes;
            try (var executor = Executors.newFixedThreadPool(2)) {
                var monthly = executor.submit(() -> transition(fixture, ReferenceType.MONTH_END, start));
                var always = executor.submit(() -> transition(fixture, ReferenceType.ALWAYS, start));
                start.countDown();
                outcomes = List.of(monthly.get(20, TimeUnit.SECONDS), always.get(20, TimeUnit.SECONDS));
            }
            assertEquals(1, outcomes.stream().filter(value -> value.startsWith("OK:")).count());
            assertEquals(1, outcomes.stream().filter("CONFLICT"::equals).count());
            var winner = ReferenceType.valueOf(outcomes.stream().filter(value -> value.startsWith("OK:"))
                    .findFirst().orElseThrow().substring(3));
            transaction.executeWithoutResult(status -> {
                var template = em.find(TaskTemplate.class, fixture.templateId());
                assertEquals(winner, template.getReferenceType());
                assertEquals(1, template.getVersion());
                assertEquals(2, template.getRevision());
                assertEquals(winner == ReferenceType.MONTH_END ? 6L : 2L, countCurrentReference(fixture, winner));
                assertEquals(1L, auditCount(fixture.templateId()));
                assertEquals(1L, countIssues(fixture));
                assertOriginalCompletion(fixture);
                assertTrue(em.find(Task.class, fixture.pendingId()).isSuperseded());
            });
        } finally {
            transaction.executeWithoutResult(status -> cleanup(fixture));
        }
    }

    // 독립된 두 과정에 완료·미완료를 커밋해 실제 롤백과 경합 이후를 확인한다.
    private TransitionFixture prepare() {
        var fixture = fixture();
        var template = template(fixture, ReferenceType.COURSE_START);
        var start = LocalDate.of(2027, 1, 1);
        var end = LocalDate.of(2027, 3, 31);
        var done = task(course(fixture, start, end), template);
        var pending = task(course(fixture, start, end), template);
        done.complete();
        done.review();
        em.flush();
        return new TransitionFixture(fixture, template.getId(), done.getId(), pending.getId(),
                done.getVersion(), done.getDeadlineAdjustment());
    }

    // 동시에 시작한 각 요청은 서비스 트랜잭션을 별도로 열고 결과를 반환한다.
    private String transition(TransitionFixture fixture, ReferenceType type, CountDownLatch start) throws Exception {
        start.await();
        try {
            service.update(fixture.data().actor(), Long.toString(fixture.templateId()), request(patch(type)));
            return "OK:" + type;
        } catch (BusinessException exception) {
            return exception.getErrorCode().name();
        }
    }

    // 새 기준 반영 이후에도 원래 완료·확인과 버전·마감이 보존돼야 한다.
    private void assertOriginalCompletion(TransitionFixture fixture) {
        var done = em.find(Task.class, fixture.doneId());
        assertEquals("REVIEWED", done.getStatus());
        assertEquals(ReferenceType.COURSE_START, done.getReferenceTypeSnapshot());
        assertEquals(fixture.doneVersion(), done.getVersion());
        assertEquals(fixture.deadline(), done.getDeadlineAdjustment());
        assertFalse(done.isSuperseded());
    }

    // 새 기준의 현재 발생분만 세어 보존한 다른 기준의 완료 기록과 구분한다.
    private long countCurrentReference(TransitionFixture fixture, ReferenceType type) {
        return em.createQuery("""
                select count(t) from Task t where t.template.id = :id
                  and t.superseded = false and t.referenceTypeSnapshot = :type
                """, Long.class).setParameter("id", fixture.templateId()).setParameter("type", type).getSingleResult();
    }

    // 해당 템플릿의 불일치가 부분 커밋되거나 중복 생성되지 않았는지 센다.
    private long countIssues(TransitionFixture fixture) {
        return em.createQuery("select count(i) from TaskIssue i where i.task.template.id = :id", Long.class)
                .setParameter("id", fixture.templateId()).getSingleResult();
    }

    // 모든 전환은 같은 최초 version으로 요청하고 상시의 금지 설정을 명시적으로 해제한다.
    private static String patch(ReferenceType type) {
        return """
                {"version":0,"referenceType":"%s","defaultOffsetDays":%s,
                 "longOffsetDays":null,"shortOffsetDays":null,"requiresReview":%s}
                """.formatted(type, type == ReferenceType.ALWAYS ? "null" : "0", type != ReferenceType.ALWAYS);
    }

    // 커밋한 독립 시험 데이터만 FK 역순으로 정리하고 다른 실행의 데이터는 건드리지 않는다.
    private void cleanup(TransitionFixture fixture) {
        long businessId = fixture.data().business().getId();
        jdbc.update("DELETE FROM task_issues WHERE task_id IN (SELECT id FROM tasks WHERE business_id = ?)", businessId);
        jdbc.update("DELETE FROM audit_logs WHERE target_type = 'TEMPLATE' AND target_id = ?", fixture.templateId());
        jdbc.update("DELETE FROM tasks WHERE business_id = ?", businessId);
        jdbc.update("DELETE FROM courses WHERE business_id = ?", businessId);
        jdbc.update("DELETE FROM task_templates WHERE business_id = ?", businessId);
        jdbc.update("DELETE FROM user_roles WHERE user_id = ?", fixture.data().user().getId());
        jdbc.update("DELETE FROM users WHERE id = ?", fixture.data().user().getId());
        jdbc.update("DELETE FROM businesses WHERE id = ?", businessId);
        jdbc.update("DELETE FROM areas WHERE id = ?", fixture.data().area().getId());
        jdbc.update("DELETE FROM org_units WHERE id = ?", fixture.data().org().getId());
    }

    private record TransitionFixture(
            Fixture data, // 독립 사업·조직·영역·관리자와 인증 정보

            long templateId, // 전환할 템플릿

            long doneId, // 보존할 완료·확인 업무

            long pendingId, // 전환 때 대체할 미완료 업무

            long doneVersion, // 완료·확인 직후 저장 버전

            DeadlineResult deadline // 완료 당시 마감 보정 원본
    ) {
    }
}

package com.team1.portal.domain.task.service;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.ResolveTaskIssueRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest
class TaskIssueResolutionPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private TaskIssueResolutionService service;

    @MockitoSpyBean
    private AuditLogRepository audits;

    // 해결과 재전송 뒤에도 원래 완료·마감·버전·발견 원문과 최초 해결 메타데이터를 유지한다.
    @Test
    void persistsResolutionAndReplayWithoutChangingOriginalTask() {
        var tx = new TransactionTemplate(transactions);
        var fixture = tx.execute(status -> fixture());
        assertNotNull(fixture);
        try {
            var first = service.resolve(admin(fixture.actor()), fixture.issue().toString(), new ResolveTaskIssueRequest(" 확인 "));
            var replay = service.resolve(admin(fixture.actor()), fixture.issue().toString(), new ResolveTaskIssueRequest("확인"));
            assertEquals(first.issue().resolvedAt(), replay.issue().resolvedAt());
            assertEquals(fixture.actor().toString(), first.issue().resolvedBy());
            tx.executeWithoutResult(status -> {
                var task = em.find(Task.class, fixture.task());
                assertEquals("REVIEWED", task.getStatus());
                assertEquals(0L, task.getVersion());
                assertEquals(LocalDate.of(2027, 1, 4), task.getDueDate());
                var issue = em.find(TaskIssue.class, fixture.issue());
                var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
                assertEquals(mapper.readTree("{\"before\":{},\"expected\":[]}"), mapper.readTree(issue.getDetails()));
                assertEquals("확인", issue.getResolutionNote());
                assertEquals(1L, auditCount(fixture.issue()));
                assertEquals(0L, em.createQuery("select count(a) from TaskAction a where a.taskId = :id", Long.class)
                        .setParameter("id", fixture.task()).getSingleResult());
            });
        } finally {
            tx.executeWithoutResult(status -> cleanup(fixture));
        }
    }

    // 동시에 해결하면 동일 요청은 재사용하고 다른 처리자는 하나만 성공하며 감사도 한 번 남는다.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void serializesConcurrentRetriesAndCompetingActors(boolean retry) throws Exception {
        var tx = new TransactionTemplate(transactions);
        var fixture = tx.execute(status -> fixture());
        assertNotNull(fixture);
        var executor = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try {
            var jobs = java.util.stream.IntStream.range(0, 2).mapToObj(index -> executor.submit(() -> {
                ready.countDown();
                if (!start.await(20, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("해결 요청 시작 신호를 받지 못했습니다.");
                }
                try {
                    long actor = index == 0 || retry ? fixture.actor() : fixture.otherActor();
                    service.resolve(admin(actor), fixture.issue().toString(), new ResolveTaskIssueRequest("확인"));
                    return true;
                } catch (BusinessException error) {
                    assertEquals(ErrorCode.CONFLICT, error.getErrorCode());
                    return false;
                }
            })).toList();
            assertTrue(ready.await(20, TimeUnit.SECONDS));
            start.countDown();
            int success = 0;
            for (var job : jobs) {
                if (job.get(30, TimeUnit.SECONDS)) {
                    success++;
                }
            }
            assertEquals(retry ? 2 : 1, success);
            tx.executeWithoutResult(status -> {
                assertNotNull(em.find(TaskIssue.class, fixture.issue()).getResolvedAt());
                assertEquals(1L, auditCount(fixture.issue()));
                assertEquals(0L, em.find(Task.class, fixture.task()).getVersion());
            });
        } finally {
            start.countDown();
            executor.shutdownNow();
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("해결 요청 종료를 확인할 수 없습니다.");
            }
            tx.executeWithoutResult(status -> cleanup(fixture));
        }
    }

    // 감사 저장이 실패하면 이미 flush한 해결 표시도 롤백되고 완료 원본은 그대로 남는다.
    @Test
    void rollsBackResolutionWhenAuditFails() {
        var tx = new TransactionTemplate(transactions);
        var fixture = tx.execute(status -> fixture());
        assertNotNull(fixture);
        try {
            doThrow(new IllegalStateException("audit failed")).when(audits).saveAndFlush(any());
            assertThrows(IllegalStateException.class, () -> service.resolve(admin(fixture.actor()),
                    fixture.issue().toString(), new ResolveTaskIssueRequest("확인")));
            tx.executeWithoutResult(status -> {
                var issue = em.find(TaskIssue.class, fixture.issue());
                assertNull(issue.getResolvedAt());
                assertNull(issue.getResolvedBy());
                assertEquals(0L, auditCount(fixture.issue()));
                assertEquals("REVIEWED", em.find(Task.class, fixture.task()).getStatus());
                assertEquals(0L, em.find(Task.class, fixture.task()).getVersion());
            });
        } finally {
            reset(audits);
            tx.executeWithoutResult(status -> cleanup(fixture));
        }
    }

    // 커밋된 독립 과정·완료 업무·불일치와 실제 사용자 FK를 준비한다.
    private Fixture fixture() {
        String key = UUID.randomUUID().toString();
        var business = new Business(key, 0, true);
        var org = new OrgUnit(key, 0, true, false);
        var area = new Area(key, key, 0, true, false);
        var actor = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
        var other = new User(key + "-other@example.com", "다른 관리자", UserStatus.ACTIVE, null);
        for (var value : List.of(business, org, area, actor, other)) {
            em.persist(value);
        }
        var course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), key,
                org.getId().toString(), key, LocalDate.of(2027, 1, 4), LocalDate.of(2027, 3, 31), null, List.of()));
        em.persist(course);
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(business.getId().toString(),
                area.getId().toString(), key, "완료 업무", null, ReferenceType.COURSE_START, 0,
                null, null, null, null, null, true, 0, List.of(), List.of()));
        em.persist(template);
        var task = new Task(course, template, 0, null, 0,
                new BusinessDayCalculator().calculate(course.getStartDate(), 0, Set.of()));
        task.complete();
        task.review();
        em.persist(task);
        var issue = new TaskIssue(task, "{\"before\":{},\"expected\":[]}", Instant.EPOCH);
        em.persist(issue);
        em.flush();
        return new Fixture(business.getId(), org.getId(), area.getId(), course.getId(), template.getId(),
                task.getId(), issue.getId(), actor.getId(), other.getId());
    }

    // 불일치 해결 감사만 세어 다른 기능의 감사와 구분한다.
    private long auditCount(long id) {
        return em.createQuery("select count(a) from AuditLog a where a.targetType = 'TASK_ISSUE' and a.targetId = :id", Long.class)
                .setParameter("id", id).getSingleResult();
    }

    // 자식부터 제거해 커밋된 병렬 시험 자료를 다른 시험에 남기지 않는다.
    private void cleanup(Fixture fixture) {
        em.createQuery("delete from AuditLog a where a.targetType = 'TASK_ISSUE' and a.targetId = :id")
                .setParameter("id", fixture.issue()).executeUpdate();
        for (var row : List.of(new Object[]{TaskIssue.class, fixture.issue()}, new Object[]{Task.class, fixture.task()},
                new Object[]{Course.class, fixture.course()}, new Object[]{TaskTemplate.class, fixture.template()},
                new Object[]{Area.class, fixture.area()}, new Object[]{OrgUnit.class, fixture.org()},
                new Object[]{Business.class, fixture.business()}, new Object[]{User.class, fixture.actor()},
                new Object[]{User.class, fixture.otherActor()})) {
            em.remove(em.getReference((Class<?>) row[0], row[1]));
            em.flush();
        }
    }

    // 서비스 처리 권한에 실제 사용자 ID를 사용하는 관리자 응답을 만든다.
    private AuthResponse.UserInfo admin(long id) {
        return new AuthResponse.UserInfo(Long.toString(id), "admin@example.com", "관리자", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }

    private record Fixture(
            Long business, // 독립 사업

            Long org, // 독립 조직

            Long area, // 독립 영역

            Long course, // 독립 과정

            Long template, // 독립 템플릿

            Long task, // 원형을 유지할 업무

            Long issue, // 해결할 불일치

            Long actor, // 최초 처리자

            Long otherActor // 경합 처리자
    ) {
    }
}

package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class TaskCancellationConcurrencyTest {
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private TaskCompletionService completion;
    @Autowired
    private TaskReviewService review;
    @Autowired
    private TaskCancellationService cancellation;

    // 서로 다른 UUID로 같은 완료를 취소하면 하나만 성공
    @Test
    void simultaneousCancellationsProduceOneAction() throws Exception {
        runConcurrent(false, false);
    }

    // 동일 취소 요청의 동시 재전송은 성공 응답 두 개와 취소 이력 하나
    @Test
    void simultaneousRetriesReuseCancellation() throws Exception {
        runConcurrent(true, false);
    }

    // 확인과 완료 취소가 경합해도 같은 version에서 하나만 성공
    @Test
    void reviewAndCancellationCannotBothUseSameVersion() throws Exception {
        runConcurrent(false, true);
    }

    // 전용 완료 업무를 커밋하고 실제 서비스 트랜잭션 두 개의 결과 확인
    private void runConcurrent(boolean sameRequest, boolean reviewRace) throws Exception {
        var transaction = new TransactionTemplate(transactions);
        var fixture = transaction.execute(status -> createFixture());
        assertNotNull(fixture);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var start = new CountDownLatch(1);
            var firstId = UUID.randomUUID();
            var first = executor.submit(() -> invoke(fixture, firstId, start, false));
            var second = executor.submit(() -> invoke(fixture, sameRequest ? firstId : UUID.randomUUID(), start, reviewRace));
            start.countDown();
            var results = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
            assertEquals(sameRequest ? 0 : 1, results.stream().filter(ErrorCode.CONFLICT::equals).count());
            assertEquals(sameRequest ? 2 : 1, results.stream().filter(v -> v instanceof String).count());
            transaction.executeWithoutResult(status -> {
                var task = entityManager.find(Task.class, fixture.taskId());
                assertTrue(List.of("TODO", "REVIEWED").contains(task.getStatus()));
                assertEquals(2, task.getVersion());
                assertEquals(2L, entityManager.createQuery(
                                "select count(a) from TaskAction a where a.taskId = :id", Long.class)
                        .setParameter("id", fixture.taskId()).getSingleResult());
            });
        } finally {
            executor.shutdownNow();
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("취소 경합 요청 종료를 확인할 수 없습니다.");
            }
            transaction.executeWithoutResult(status -> removeFixture(fixture));
        }
    }

    // 같은 최초 버전을 유지한 채 확인 또는 취소 요청 실행
    private Object invoke(
            Fixture fixture, // 전용 업무·완료 원본·처리자
            UUID requestId, // 이번 요청의 전역 UUID
            CountDownLatch start, // 동시 시작 신호
            boolean reviewing // 확인과 취소 사이의 경합 여부
    ) throws InterruptedException {
        start.await();
        try {
            if (reviewing) {
                return review.review(fixture.user(), fixture.taskId().toString(),
                        new ReviewTaskRequest(1L, requestId, null)).task().status();
            }
            return cancellation.cancelCompletion(fixture.user(), fixture.taskId().toString(),
                    new CancelTaskRequest(1L, requestId, fixture.completionId(), null)).task().status();
        } catch (BusinessException exception) {
            return exception.getErrorCode();
        }
    }

    // 원본 데이터와 구분되는 전용 사업과 완료 이력을 JPA·서비스로 생성
    private Fixture createFixture() {
        var key = UUID.randomUUID().toString();
        var business = persist(new Business("취소 경합 " + key, 0, true));
        var org = persist(new OrgUnit("취소 경합 " + key, 0, true, false));
        var area = persist(new Area("X-" + key, "취소 경합 " + key, 0, true, false));
        var actor = persist(new User(key + "@example.com", "취소 검증", UserStatus.ACTIVE, org));
        var course = persist(new Course(business, org, new CreateCourseRequest(
                business.getId().toString(), key, org.getId().toString(), "취소 검증",
                LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 31), null, List.of())));
        var template = persist(new TaskTemplate(business, area, new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), key, "취소 업무", null,
                ReferenceType.COURSE_START, 0, null, null, null, null, null, true, 0, List.of(), List.of())));
        var task = persist(new Task(course, template, 0, null, 0,
                new BusinessDayCalculator().calculate(course.getStartDate(), 0, Set.of())));
        var user = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                        UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var done = completion.complete(user, task.getId().toString(),
                new CompleteTaskRequest(0L, UUID.randomUUID(), null)).task();
        return new Fixture(business.getId(), org.getId(), area.getId(), actor.getId(),
                course.getId(), template.getId(), task.getId(), done.completionActionLogId(), user);
    }

    // 이번 시험 ID만 삭제하고 기존 데이터·시퀀스는 유지
    private void removeFixture(Fixture fixture) {
        entityManager.createQuery("delete from TaskAction a where a.taskId = :id")
                .setParameter("id", fixture.taskId()).executeUpdate();
        entityManager.remove(entityManager.find(Task.class, fixture.taskId()));
        entityManager.flush();
        entityManager.remove(entityManager.find(TaskTemplate.class, fixture.templateId()));
        entityManager.remove(entityManager.find(Course.class, fixture.courseId()));
        entityManager.flush();
        entityManager.remove(entityManager.find(User.class, fixture.actorId()));
        entityManager.flush();
        entityManager.remove(entityManager.find(Area.class, fixture.areaId()));
        entityManager.remove(entityManager.find(OrgUnit.class, fixture.orgId()));
        entityManager.remove(entityManager.find(Business.class, fixture.businessId()));
    }

    // 현재 테스트 트랜잭션에 저장하고 생성 ID 사용 준비
    private <T> T persist(T value) {
        entityManager.persist(value);
        return value;
    }

    private record Fixture(
            Long businessId, // 전용 사업 ID
            Long orgId, // 전용 조직 ID
            Long areaId, // 전용 영역 ID
            Long actorId, // 실제 처리자 FK
            Long courseId, // 잠금 대상 과정 ID
            Long templateId, // 적용 템플릿 ID
            Long taskId, // 경합 대상 업무 ID
            String completionId, // 최초 완료 원본 이력 ID
            AuthResponse.UserInfo user // 테스트용 관리자 권한
    ) {
    }
}

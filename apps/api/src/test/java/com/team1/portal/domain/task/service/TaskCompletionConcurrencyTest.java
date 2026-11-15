package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.BulkReviewTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.CreateTaskMemoRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskMemo;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class TaskCompletionConcurrencyTest {

    @Autowired
    private EntityManager entityManager;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private TaskCompletionService completion;
    @Autowired
    private TaskReviewService review;
    @Autowired
    private TaskMemoService memos;
    @Autowired
    private CourseRepository courses;

    // 뒤쪽 업무의 버전·권한·상태 오류는 먼저 저장한 확인 상태·버전·이력도 실제로 롤백한다.
    @ParameterizedTest
    @ValueSource(strings = {"version", "permission", "status"})
    void bulkFailureRollsBackEarlierReview(String failure) {
        var transaction = new TransactionTemplate(transactions);
        var first = transaction.execute(status -> createFixture(true));
        var second = transaction.execute(status -> createFixture(!failure.equals("status")));
        try {
            var actor = failure.equals("permission")
                    ? new AuthResponse.UserInfo(first.user().id(), first.user().email(), first.user().name(),
                            UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                                    UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                                    LeaderType.ORG_UNIT, null,
                                    new AuthResponse.OrgUnitInfo(first.orgId().toString(), "시험 조직"))))
                    : first.user();
            var request = new BulkReviewTaskRequest(List.of(
                    new BulkReviewTaskRequest.Item(first.taskId().toString(), 1L, UUID.randomUUID(), "첫 확인"),
                    new BulkReviewTaskRequest.Item(second.taskId().toString(),
                            failure.equals("version") ? 0L : 1L, UUID.randomUUID(), "실패 대상")));

            var error = assertThrows(BusinessException.class, () -> review.reviewBulk(actor, request));
            assertEquals(failure.equals("permission") ? ErrorCode.ACCESS_DENIED : ErrorCode.CONFLICT,
                    error.getErrorCode());
            transaction.executeWithoutResult(status -> {
                var stored = entityManager.find(Task.class, first.taskId());
                assertEquals("DONE", stored.getStatus());
                assertEquals(1L, stored.getVersion());
                for (var fixture : List.of(first, second)) {
                    assertEquals(0L, entityManager.createQuery(
                                    "select count(a) from TaskAction a where a.taskId = :id and a.action = 'REVIEW'",
                                    Long.class).setParameter("id", fixture.taskId()).getSingleResult());
                }
            });
        } finally {
            transaction.executeWithoutResult(status -> {
                removeFixture(second);
                removeFixture(first);
            });
        }
    }

    // 반대 순서의 동시 일괄 재전송도 교착 없이 요청 순서·최초 버전·단일 확인 이력을 유지한다.
    @Test
    void bulkReviewAcrossCoursesReplaysWithoutDuplicateActions() throws Exception {
        var transaction = new TransactionTemplate(transactions);
        var first = transaction.execute(status -> createFixture(true));
        var second = transaction.execute(status -> createFixture(true));
        try {
            var request = new BulkReviewTaskRequest(List.of(
                    new BulkReviewTaskRequest.Item(second.taskId().toString(), 1L, UUID.randomUUID(), " 두 번째 "),
                    new BulkReviewTaskRequest.Item(first.taskId().toString(), 1L, UUID.randomUUID(), null)));
            var reversed = new BulkReviewTaskRequest(List.of(request.items().getLast(), request.items().getFirst()));
            var start = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var forward = executor.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return review.reviewBulk(first.user(), request);
                });
                var backward = executor.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return review.reviewBulk(first.user(), reversed);
                });
                start.countDown();
                assertEquals(second.taskId().toString(), forward.get(10, TimeUnit.SECONDS).items().getFirst().id());
                assertEquals(first.taskId().toString(), backward.get(10, TimeUnit.SECONDS).items().getFirst().id());
            }
            for (int attempt = 0; attempt < 2; attempt++) {
                var result = review.reviewBulk(first.user(), request);
                assertEquals(List.of(second.taskId().toString(), first.taskId().toString()),
                        result.items().stream().map(value -> value.id()).toList());
                assertTrue(result.items().stream().allMatch(value -> value.status().equals("REVIEWED")
                        && value.version() == 2L && !value.canReview()));
            }
            transaction.executeWithoutResult(status -> {
                for (var fixture : List.of(first, second)) {
                    assertEquals(1L, entityManager.createQuery(
                                    "select count(a) from TaskAction a where a.taskId = :id and a.action = 'REVIEW'",
                                    Long.class).setParameter("id", fixture.taskId()).getSingleResult());
                }
            });
        } finally {
            transaction.executeWithoutResult(status -> {
                removeFixture(second);
                removeFixture(first);
            });
        }
    }

    // 동일 UUID의 동시 재전송은 두 호출 모두 성공하되 이력·버전은 한 번만 변경
    @Test
    void simultaneousRetriesReuseOneAction() throws Exception {
        runConcurrent(true);
    }

    // 서로 다른 확인 요청은 한 번만 성공하고 완료·확인 이력을 각각 하나씩 유지
    @Test
    void simultaneousReviewsProduceOneReviewAction() throws Exception {
        runConcurrent(false, true);
    }

    // 같은 UUID의 동시 확인 재전송은 두 응답 모두 성공하고 확인 이력은 하나
    @Test
    void simultaneousReviewRetriesReuseOneAction() throws Exception {
        runConcurrent(true, true);
    }

    // 상시 메모 동시 재전송은 한 건만 저장하고 서로 다른 요청은 둘 다 누적
    @Test
    void simultaneousMemoRequestsPreserveDistinctEntriesAndReuseRetries() throws Exception {
        var transaction = new TransactionTemplate(transactions);
        for (boolean retry : List.of(true, false)) {
            var fixture = transaction.execute(status -> createFixture(false, true));
            assertNotNull(fixture);
            var executor = Executors.newFixedThreadPool(2);
            try {
                var start = new CountDownLatch(1);
                UUID firstId = UUID.randomUUID();
                UUID secondId = retry ? firstId : UUID.randomUUID();
                var first = executor.submit(() -> {
                    start.await();
                    return memos.add(fixture.user(), fixture.taskId().toString(),
                            new CreateTaskMemoRequest(firstId, "동시 메모"));
                });
                var second = executor.submit(() -> {
                    start.await();
                    return memos.add(fixture.user(), fixture.taskId().toString(),
                            new CreateTaskMemoRequest(secondId, "동시 메모"));
                });
                start.countDown();
                var results = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
                assertEquals(retry ? 1L : 2L, results.stream().filter(TaskMemoService.CreatedMemo::created).count());
                assertEquals(retry ? 1L : 2L,
                        results.stream().map(value -> value.response().memo().id()).distinct().count());
                transaction.executeWithoutResult(status -> {
                    var stored = entityManager.createQuery("select m from TaskMemo m where m.taskId = :id", TaskMemo.class)
                            .setParameter("id", fixture.taskId()).getResultList();
                    assertEquals(retry ? 1 : 2, stored.size());
                    var task = entityManager.find(Task.class, fixture.taskId());
                    assertEquals("TODO", task.getStatus());
                    assertEquals(0L, task.getVersion());
                    assertNull(task.getDueDate());
                    assertEquals(0L, entityManager.createQuery("select count(a) from TaskAction a where a.taskId = :id", Long.class)
                            .setParameter("id", fixture.taskId()).getSingleResult());
                });
            } finally {
                executor.shutdownNow();
                if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("상시 메모 동시 요청 종료를 확인할 수 없습니다.");
                }
                transaction.executeWithoutResult(status -> {
                    entityManager.createQuery("delete from TaskMemo m where m.taskId = :id")
                            .setParameter("id", fixture.taskId()).executeUpdate();
                    removeFixture(fixture);
                });
            }
        }
    }

    // 과정 변경이 먼저 잠금을 얻으면 새 메모는 기다린 뒤 확정된 보관 상태로 거부
    // 보관 API는 미구현이므로 같은 과정 잠금을 사용하는 변경 트랜잭션을 직접 구성
    @Test
    void memoWaitsForCourseLockAndRejectsCommittedArchive() throws Exception {
        var transaction = new TransactionTemplate(transactions);
        var fixture = transaction.execute(status -> createFixture(false, true));
        assertNotNull(fixture);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var pending = transaction.execute(status -> {
                var course = courses.findLockedById(fixture.courseId()).orElseThrow();
                var started = new CountDownLatch(1);
                var request = executor.submit(() -> {
                    started.countDown();
                    try {
                        memos.add(fixture.user(), fixture.taskId().toString(),
                                new CreateTaskMemoRequest(UUID.randomUUID(), "보관과 경합하는 새 메모"));
                        return null;
                    } catch (BusinessException exception) {
                        return exception.getErrorCode();
                    }
                });
                try {
                    assertTrue(started.await(5, TimeUnit.SECONDS));
                    assertThrows(TimeoutException.class, () -> request.get(300, TimeUnit.MILLISECONDS),
                            "과정 변경 트랜잭션이 끝나기 전에 메모가 처리되면 안 됩니다.");
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("메모 경합 시작을 기다리지 못했습니다.", exception);
                }
                ReflectionTestUtils.setField(course, "deletedAt", Instant.now());
                entityManager.flush();
                return request;
            });
            assertNotNull(pending);
            assertEquals(ErrorCode.CONFLICT, pending.get(20, TimeUnit.SECONDS));
            transaction.executeWithoutResult(status -> {
                assertEquals(0L, entityManager.createQuery(
                                "select count(m) from TaskMemo m where m.taskId = :id", Long.class)
                        .setParameter("id", fixture.taskId()).getSingleResult());
                assertEquals(0L, entityManager.find(Task.class, fixture.taskId()).getVersion());
            });
        } finally {
            executor.shutdownNow();
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("과정 보관과 메모 경합 종료를 확인할 수 없습니다.");
            }
            transaction.executeWithoutResult(status -> {
                entityManager.createQuery("delete from TaskMemo m where m.taskId = :id")
                        .setParameter("id", fixture.taskId()).executeUpdate();
                removeFixture(fixture);
            });
        }
    }

    // 기존 완료 경합 검증은 완료 모드로 실행
    private void runConcurrent(boolean sameRequest) throws Exception {
        runConcurrent(sameRequest, false);
    }

    // 서로 다른 스레드가 볼 전용 데이터를 커밋하고 해당 ID의 데이터만 finally에서 제거
    private void runConcurrent(boolean sameRequest, boolean reviewing) throws Exception {
        var transaction = new TransactionTemplate(transactions);
        var fixture = transaction.execute(status -> createFixture(reviewing));
        assertNotNull(fixture);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var start = new CountDownLatch(1);
            UUID firstId = UUID.randomUUID();
            var first = executor.submit(() -> invoke(fixture, firstId, start, reviewing));
            var second = executor.submit(() -> invoke(fixture, sameRequest ? firstId : UUID.randomUUID(), start, reviewing));
            start.countDown();
            var results = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
            assertEquals(sameRequest ? 2 : 1, results.stream().filter((reviewing ? "REVIEWED" : "DONE")::equals).count());
            assertEquals(sameRequest ? 0 : 1, results.stream().filter(ErrorCode.CONFLICT::equals).count());
            transaction.executeWithoutResult(status -> {
                var task = entityManager.find(Task.class, fixture.taskId());
                assertEquals(reviewing ? "REVIEWED" : "DONE", task.getStatus());
                assertEquals(reviewing ? 2 : 1, task.getVersion());
                assertEquals(reviewing ? 2L : 1L, entityManager.createQuery(
                                "select count(a) from TaskAction a where a.taskId = :id", Long.class)
                        .setParameter("id", fixture.taskId()).getSingleResult());
            });
        } finally {
            executor.shutdownNow();
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("동시 완료 요청 종료를 확인할 수 없습니다.");
            }
            transaction.executeWithoutResult(status -> removeFixture(fixture));
        }
    }

    // 시작 시점을 맞춰 실제 서비스 트랜잭션에서 완료 또는 충돌 결과 획득
    private Object invoke(
            Fixture fixture, // 전용 업무·처리자 정보
            UUID requestId, // 이번 요청의 중복 방지 키
            CountDownLatch start, // 두 요청의 동시 시작 제어
            boolean reviewing // true면 확인, false면 완료
    ) throws InterruptedException {
        start.await();
        try {
            if (reviewing) {
                return review.review(fixture.user(), fixture.taskId().toString(),
                        new ReviewTaskRequest(1L, requestId, "동시 확인")).task().status();
            }
            return completion.complete(fixture.user(), fixture.taskId().toString(),
                    new CompleteTaskRequest(0L, requestId, "동시 완료")).task().status();
        } catch (BusinessException exception) {
            return exception.getErrorCode();
        }
    }

    // 기존 완료 경합은 일반 업무로 준비
    private Fixture createFixture(boolean reviewing) {
        return createFixture(reviewing, false);
    }

    // 기존 개발 데이터와 구분되는 전용 사업·계정·업무를 JPA로 생성
    private Fixture createFixture(boolean reviewing, boolean always) {
        String key = UUID.randomUUID().toString();
        var business = persist(new Business("완료 경합 " + key, 0, true));
        var org = persist(new OrgUnit("완료 경합 " + key, 0, true, false));
        var area = persist(new Area("C-" + key, "완료 경합 " + key, 0, true, false));
        var actor = persist(new User(key + "@example.com", "경합 검증", UserStatus.ACTIVE, org));
        var course = persist(new Course(business, org, new CreateCourseRequest(
                business.getId().toString(), key, org.getId().toString(), "완료 경합",
                LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 31), null, List.of())));
        var template = persist(new TaskTemplate(business, area, new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), key, "완료 업무", null,
                always ? ReferenceType.ALWAYS : ReferenceType.COURSE_START, always ? null : 0,
                null, null, null, null, null, !always, 0, List.of(), List.of())));
        var task = persist(new Task(course, template, 0, null, always ? null : 0,
                always ? null : new BusinessDayCalculator().calculate(course.getStartDate(), 0, Set.of())));
        var user = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                        UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var fixture = new Fixture(business.getId(), org.getId(), area.getId(), actor.getId(),
                course.getId(), template.getId(), task.getId(), user);
        if (reviewing) {
            completion.complete(user, task.getId().toString(), new CompleteTaskRequest(0L, UUID.randomUUID(), null));
        }
        return fixture;
    }

    // 이번 시험이 만든 정확한 ID만 역순으로 삭제하며 기존 행·시퀀스는 수정하지 않음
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

    // 엔티티를 현재 시험 트랜잭션에 저장하고 생성 ID 반환 준비
    private <T> T persist(T entity) {
        entityManager.persist(entity);
        return entity;
    }

    private record Fixture(
            Long businessId, // 이번 시험 사업
            Long orgId, // 이번 시험 조직
            Long areaId, // 이번 시험 영역
            Long actorId, // 실제 actor FK를 충족하는 계정
            Long courseId, // 잠금 대상 과정
            Long templateId, // 시험 템플릿
            Long taskId, // 경합시킬 동일 업무
            AuthResponse.UserInfo user // 시험용 관리자 권한
    ) {
    }
}

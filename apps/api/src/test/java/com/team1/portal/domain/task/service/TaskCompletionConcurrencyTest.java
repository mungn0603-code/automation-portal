package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.dto.CourseDeletionResponse;
import com.team1.portal.domain.course.dto.RestoreCourseRequest;
import com.team1.portal.domain.course.service.CourseLifecycleService;
import com.team1.portal.domain.course.service.CourseRestoreService;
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
import org.junit.jupiter.params.provider.CsvSource;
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
    @Autowired
    private CourseLifecycleService lifecycle;
    @Autowired
    private CourseRestoreService restoration;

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
                transaction.executeWithoutResult(status -> removeFixture(fixture));
            }
        }
    }

    // 완료·메모가 먼저 커밋되면 보관하며 삭제·보관이 먼저면 새 처리를 거부하고 이력을 잃지 않는다.
    @ParameterizedTest
    @CsvSource({
            "false,WRITE_FIRST", "true,WRITE_FIRST", "false,ARCHIVE_FIRST", "true,ARCHIVE_FIRST",
            "false,DELETE_FIRST", "true,DELETE_FIRST"
    })
    void processingAndDeletionRespectTheCommittedCourseLock(boolean memo, String first) throws Exception {
        var transaction = new TransactionTemplate(transactions);
        var fixture = transaction.execute(status -> createFixture(false, memo));
        assertNotNull(fixture);
        var executor = Executors.newSingleThreadExecutor();
        try {
            if (first.equals("ARCHIVE_FIRST")) {
                recordLifecycleProcessing(fixture, memo);
            }
            var pending = transaction.execute(status -> {
                courses.findLockedById(fixture.courseId()).orElseThrow();
                if (first.equals("WRITE_FIRST")) {
                    recordLifecycleProcessing(fixture, memo);
                }
                var started = new CountDownLatch(1);
                var request = executor.submit(() -> {
                    started.countDown();
                    try {
                        if (first.equals("WRITE_FIRST")) {
                            return (Object) lifecycle.delete(
                                    fixture.user(), fixture.courseId().toString(), 0L
                            ).disposition();
                        }
                        recordLifecycleProcessing(fixture, memo);
                        return "PROCESSED";
                    } catch (BusinessException exception) {
                        return exception.getErrorCode();
                    }
                });
                try {
                    assertTrue(started.await(5, TimeUnit.SECONDS));
                    assertThrows(TimeoutException.class, () -> request.get(300, TimeUnit.MILLISECONDS),
                            "과정 잠금의 선행 변경이 커밋되기 전에 후행 요청이 처리되면 안 됩니다.");
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("수명주기 경합 시작을 기다리지 못했습니다.", exception);
                }
                if (!first.equals("WRITE_FIRST")) {
                    var disposition = lifecycle.delete(fixture.user(), fixture.courseId().toString(), 0L).disposition();
                    assertEquals(first.equals("DELETE_FIRST") ? CourseDeletionResponse.Disposition.DELETED
                            : CourseDeletionResponse.Disposition.ARCHIVED, disposition);
                }
                return request;
            });
            assertNotNull(pending);
            Object expected = first.equals("WRITE_FIRST") ? CourseDeletionResponse.Disposition.ARCHIVED
                    : first.equals("DELETE_FIRST") ? ErrorCode.NOT_FOUND : ErrorCode.CONFLICT;
            assertEquals(expected, pending.get(20, TimeUnit.SECONDS));
            transaction.executeWithoutResult(status -> {
                if (first.equals("DELETE_FIRST")) {
                    assertNull(entityManager.find(Course.class, fixture.courseId()));
                    assertNull(entityManager.find(Task.class, fixture.taskId()));
                } else {
                    var course = entityManager.find(Course.class, fixture.courseId());
                    assertNotNull(course.getDeletedAt());
                    assertEquals(1L, course.getVersion());
                    var task = entityManager.find(Task.class, fixture.taskId());
                    assertEquals(memo ? "TODO" : "DONE", task.getStatus());
                    assertEquals(memo ? 0L : 1L, task.getVersion());
                }
                assertEquals(first.equals("DELETE_FIRST") || memo ? 0L : 1L,
                        entityManager.createQuery("select count(a) from TaskAction a where a.taskId = :id", Long.class)
                                .setParameter("id", fixture.taskId()).getSingleResult());
                assertEquals(first.equals("DELETE_FIRST") || !memo ? 0L : 1L,
                        entityManager.createQuery("select count(m) from TaskMemo m where m.taskId = :id", Long.class)
                                .setParameter("id", fixture.taskId()).getSingleResult());
            });
        } finally {
            executor.shutdownNow();
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("과정 삭제와 처리 경합 종료를 확인할 수 없습니다.");
            }
            transaction.executeWithoutResult(status -> removeFixture(fixture));
        }
    }

    // 저장 후반의 감사 외래 키 실패는 실제 삭제·보관·복원과 재계산을 원래 상태로 되돌린다.
    @ParameterizedTest
    @ValueSource(strings = {"DELETE", "ARCHIVE", "RESTORE"})
    void auditFailureRollsBackTheEntireCourseLifecycle(String operation) {
        var transaction = new TransactionTemplate(transactions);
        var fixture = transaction.execute(status -> createFixture(false, operation.equals("RESTORE")));
        assertNotNull(fixture);
        try {
            if (!operation.equals("DELETE")) {
                recordLifecycleProcessing(fixture, operation.equals("RESTORE"));
            }
            if (operation.equals("RESTORE")) {
                lifecycle.delete(fixture.user(), fixture.courseId().toString(), 0L);
                transaction.executeWithoutResult(status -> {
                    var template = entityManager.find(TaskTemplate.class, fixture.templateId());
                    ReflectionTestUtils.setField(template, "title", "복원 후 바뀌어야 할 상시 제목");
                    entityManager.flush();
                });
            }
            var before = transaction.execute(status -> {
                var course = entityManager.find(Course.class, fixture.courseId());
                var task = entityManager.find(Task.class, fixture.taskId());
                return new LifecycleSnapshot(course.getDeletedAt(), course.getVersion(), task.getVersion(),
                        task.getTitleSnapshot(), task.getStatus());
            });
            assertNotNull(before);
            var original = fixture.user();
            // 실제 API에서는 현재 계정 ID를 쓰며 이 참조는 감사 저장 후반의 FK 실패를 주입하기 위한 것이다.
            var missingActor = new AuthResponse.UserInfo(Long.toString(Long.MAX_VALUE), original.email(), original.name(),
                    original.status(), original.orgUnit(), original.areas(), original.roles());
            var failure = assertThrows(RuntimeException.class, () -> {
                if (operation.equals("RESTORE")) {
                    restoration.restore(missingActor, fixture.courseId().toString(),
                            new RestoreCourseRequest(before.courseVersion()));
                } else {
                    lifecycle.delete(missingActor, fixture.courseId().toString(), before.courseVersion());
                }
            });
            boolean foreignKeyFailure = false;
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof org.hibernate.exception.ConstraintViolationException violation
                        && "23503".equals(violation.getSQLState())) {
                    foreignKeyFailure = true;
                }
            }
            assertTrue(foreignKeyFailure, "저장 후반의 감사 FK 실패여야 합니다.");
            transaction.executeWithoutResult(status -> {
                var course = entityManager.find(Course.class, fixture.courseId());
                var task = entityManager.find(Task.class, fixture.taskId());
                assertNotNull(course);
                assertNotNull(task);
                assertEquals(before.archivedAt(), course.getDeletedAt());
                assertEquals(before.courseVersion(), course.getVersion());
                assertEquals(before.taskVersion(), task.getVersion());
                assertEquals(before.title(), task.getTitleSnapshot());
                assertEquals(before.status(), task.getStatus());
                assertEquals(operation.equals("ARCHIVE") ? 1L : 0L,
                        entityManager.createQuery("select count(a) from TaskAction a where a.taskId = :id", Long.class)
                                .setParameter("id", fixture.taskId()).getSingleResult());
                assertEquals(operation.equals("RESTORE") ? 1L : 0L,
                        entityManager.createQuery("select count(m) from TaskMemo m where m.taskId = :id", Long.class)
                                .setParameter("id", fixture.taskId()).getSingleResult());
                assertEquals(operation.equals("RESTORE") ? 1L : 0L,
                        entityManager.createQuery("select count(a) from AuditLog a where a.targetType = 'COURSE' and a.targetId = :id", Long.class)
                                .setParameter("id", fixture.courseId()).getSingleResult());
            });
        } finally {
            transaction.executeWithoutResult(status -> removeFixture(fixture));
        }
    }

    // 완료와 메모를 각각 실제 처리 서비스 트랜잭션으로 실행한다.
    private void recordLifecycleProcessing(Fixture fixture, boolean memo) {
        if (memo) {
            memos.add(fixture.user(), fixture.taskId().toString(),
                    new CreateTaskMemoRequest(UUID.randomUUID(), "보존할 메모"));
        } else {
            completion.complete(fixture.user(), fixture.taskId().toString(),
                    new CompleteTaskRequest(0L, UUID.randomUUID(), "보존할 완료"));
        }
    }

    private record LifecycleSnapshot(
            Instant archivedAt, // 실패 전 보관 상태

            long courseVersion, // 실패 전 과정 버전

            long taskVersion, // 실패 전 업무 버전

            String title, // 재계산 이전 업무 제목

            String status // 실패 전 완료 상태
    ) {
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
        entityManager.createQuery("delete from TaskMemo m where m.taskId = :id")
                .setParameter("id", fixture.taskId()).executeUpdate();
        entityManager.createQuery("delete from AuditLog a where a.targetType = 'COURSE' and a.targetId = :id")
                .setParameter("id", fixture.courseId()).executeUpdate();
        var task = entityManager.find(Task.class, fixture.taskId());
        if (task != null) {
            entityManager.remove(task);
        }
        entityManager.flush();
        entityManager.remove(entityManager.find(TaskTemplate.class, fixture.templateId()));
        var course = entityManager.find(Course.class, fixture.courseId());
        if (course != null) {
            entityManager.remove(course);
        }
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

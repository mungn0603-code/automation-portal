package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.calendar.service.MonthlyCycle;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CancelTaskRequest;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
import com.team1.portal.domain.task.dto.ReviewTaskRequest;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskAction;
import com.team1.portal.domain.task.repository.TaskActionRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TaskCancellationServiceTest {
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final TaskActionRepository actions = mock(TaskActionRepository.class);
    private final TaskReadService reads = mock(TaskReadService.class);
    private final TaskCancellationDeadlineService deadlines = mock(TaskCancellationDeadlineService.class);
    private final Instant now = Instant.parse("2027-04-01T00:00:00Z");
    private final TaskCancellationService service = new TaskCancellationService(
            tasks, courses, actions, new TaskReadPolicy(), reads, deadlines, Clock.fixed(now, ZoneOffset.UTC));
    private Task task;
    private Course course;
    private OrgUnit org;
    private TaskAction completion;
    private TaskAction review;
    private final CancelTaskRequest request = new CancelTaskRequest(2L, UUID.randomUUID(), "30", " 취소 ");

    // 종료된 과정의 완료·확인 이력과 새 마감 계산 결과 준비
    @BeforeEach
    void setUp() {
        var business = new Business("사업", 0, true);
        org = new OrgUnit("조직", 0, true, false);
        var area = new Area("A", "영역", 0, true, false);
        ReflectionTestUtils.setField(org, "id", 1L);
        ReflectionTestUtils.setField(area, "id", 2L);
        course = new Course(business, org, new CreateCourseRequest(
                "1", "C1", "1", "과정", LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 31), null, List.of()));
        ReflectionTestUtils.setField(course, "id", 10L);
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "2", "T1", "업무", null, ReferenceType.COURSE_START, 0, null, null,
                null, null, null, true, 0, List.of(), List.of()));
        ReflectionTestUtils.setField(template, "id", 15L);
        task = new Task(course, template, 0, null, 0, null);
        ReflectionTestUtils.setField(task, "id", 20L);
        ReflectionTestUtils.setField(task, "status", "DONE");
        ReflectionTestUtils.setField(task, "version", 2L);
        completion = new TaskAction(20L, 3L, UserRoleType.ASSIGNEE,
                new CompleteTaskRequest(0L, UUID.randomUUID(), null), "{\"old\":true}", now);
        ReflectionTestUtils.setField(completion, "id", 30L);
        review = TaskAction.review(20L, 4L, UserRoleType.LEADER,
                new ReviewTaskRequest(1L, UUID.randomUUID(), null), now);
        ReflectionTestUtils.setField(review, "id", 31L);
        when(tasks.findCourseId(20L)).thenReturn(Optional.of(10L));
        when(courses.findLockedById(10L)).thenReturn(Optional.of(course));
        when(tasks.findLockedById(20L)).thenReturn(Optional.of(task));
        when(actions.findCurrent(20L, "COMPLETE")).thenReturn(List.of(completion));
        when(actions.findCurrent(20L, "REVIEW")).thenReturn(List.of(review));
        when(actions.findById(30L)).thenReturn(Optional.of(completion));
        when(actions.findById(31L)).thenReturn(Optional.of(review));
        when(actions.saveAndFlush(any())).thenAnswer(invocation -> {
            TaskAction value = invocation.getArgument(0);
            ReflectionTestUtils.setField(value, "id", value.getCausedByActionLogId() == null ? 40L : 41L);
            return value;
        });
        when(reads.detail(any(), eq("20"))).thenReturn(new TaskResponse(null));
        var day = LocalDate.of(2027, 3, 1);
        when(deadlines.calculate(task)).thenReturn(new TaskCancellationDeadlineService.Result(
                0, 0, null, new DeadlineResult(day, day, Set.of(), 0, List.of())));
    }

    // 범위 내 리더는 담당자 원본을 취소하고 당시 완료 스냅샷은 보존
    @Test
    void leaderCancelsAssigneeCompletionAndRecalculatesDeadline() {
        service.cancelCompletion(user(UserRoleType.LEADER), "20", request);
        assertEquals("TODO", task.getStatus());
        assertEquals(LocalDate.of(2027, 3, 1), task.getDueDate());
        assertEquals("{\"old\":true}", completion.getTaskSnapshot());
        var saved = ArgumentCaptor.forClass(TaskAction.class);
        verify(actions).saveAndFlush(saved.capture());
        assertEquals("CANCEL_COMPLETION", saved.getValue().getAction());
        assertEquals(30L, saved.getValue().getTargetActionLogId());
        assertEquals(UserRoleType.LEADER, saved.getValue().getActorRole());
        assertEquals(3L, saved.getValue().getActorId());
        assertEquals(now, saved.getValue().getCreatedAt());
        assertEquals("취소", saved.getValue().getMemo());
        assertNull(saved.getValue().getCausedByActionLogId());
    }

    // 새 기간의 월 업무가 이미 완료라면 그 상태·마감은 유지하고 옛 원본만 대체
    @Test
    void linksExistingCompletedSiblingWithoutCancellingItsCompletion() {
        var sibling = monthlySibling();
        ReflectionTestUtils.setField(sibling, "status", "DONE");
        service.cancelCompletion(user(UserRoleType.ADMIN), "20", request);
        assertEquals("TODO", task.getStatus());
        assertTrue(task.isSuperseded());
        assertEquals(21L, task.getSupersededByTaskId());
        assertEquals("DONE", sibling.getStatus());
        assertEquals(0, sibling.getVersion());
        verify(actions, times(1)).saveAndFlush(any());
    }

    // 새 기간의 현재 월 업무가 있으면 취소 원본의 옛 기간은 그대로 보존
    @Test
    void matchesMonthlySiblingByActualPeriod() {
        var sibling = monthlySibling();
        service.cancelCompletion(user(UserRoleType.ADMIN), "20", request);
        assertTrue(task.isSuperseded());
        assertEquals(LocalDate.of(2027, 3, 31), task.getPeriodEnd());
        assertEquals("TODO", sibling.getStatus());
        assertEquals(21L, task.getSupersededByTaskId());
    }

    // 실제로 공존 가능한 서로 다른 옛 기간과 새 기간의 월 업무 준비
    private Task monthlySibling() {
        var cycle = new MonthlyCycle(LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 20));
        ReflectionTestUtils.setField(task.getTemplate(), "referenceType", ReferenceType.MONTH_END);
        ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.MONTH_END);
        ReflectionTestUtils.setField(task, "occurrenceNo", 3);
        ReflectionTestUtils.setField(task, "periodStart", LocalDate.of(2027, 3, 1));
        ReflectionTestUtils.setField(task, "periodEnd", LocalDate.of(2027, 3, 31));
        var deadline = new DeadlineResult(cycle.endDate(), cycle.endDate(), Set.of(), 0, List.of());
        var sibling = new Task(course, task.getTemplate(), 2, cycle, 0, deadline);
        ReflectionTestUtils.setField(sibling, "id", 21L);
        when(deadlines.calculate(task)).thenReturn(new TaskCancellationDeadlineService.Result(0, 2, cycle, deadline));
        when(tasks.findLiveMonthlySibling(10L, 15L, 20L, cycle.startDate(), cycle.endDate()))
                .thenReturn(Optional.of(sibling));
        return sibling;
    }

    // C02(연결 확인 해제 부분): 확인이 연결되면 관리자만 양쪽 원본을 검사하고 원인 ID와 같은 취소자를 보존
    @Test
    void adminCancelsCompletionAndLinkedReviewTogether() {
        ReflectionTestUtils.setField(task, "status", "REVIEWED");
        service.cancelCompletion(user(UserRoleType.ADMIN), "20", request);
        assertEquals("TODO", task.getStatus());
        var saved = ArgumentCaptor.forClass(TaskAction.class);
        verify(actions, times(2)).saveAndFlush(saved.capture());
        var root = saved.getAllValues().getFirst();
        var linked = saved.getAllValues().get(1);
        assertEquals("CANCEL_COMPLETION", root.getAction());
        assertEquals("CANCEL_REVIEW", linked.getAction());
        assertEquals(31L, linked.getTargetActionLogId());
        assertEquals(root.getId(), linked.getCausedByActionLogId());
        assertEquals(root.getActorId(), linked.getActorId());
        assertEquals(UserRoleType.ADMIN, linked.getActorRole());
        assertEquals(root.getCreatedAt(), linked.getCreatedAt());
        assertNull(linked.getRequestId());
    }

    // 리더가 완료 취소로 연결된 리더 확인을 해제하는 우회는 원자적으로 거부
    @Test
    void leaderCannotBypassReviewCancellationThroughCompletion() {
        ReflectionTestUtils.setField(task, "status", "REVIEWED");
        assertCode(ErrorCode.ACCESS_DENIED, user(UserRoleType.LEADER), request, true);
        assertEquals("REVIEWED", task.getStatus());
        verifyNoInteractions(deadlines);
        verify(actions, never()).saveAndFlush(any());
    }

    // 리더·관리자 역할로 완료한 원본은 관리자가 아닌 사용자에게 취소 불가
    @Test
    void leaderCannotCancelLeaderOrAdminOriginal() {
        for (var role : List.of(UserRoleType.LEADER, UserRoleType.ADMIN)) {
            ReflectionTestUtils.setField(completion, "actorRole", role);
            assertCode(ErrorCode.ACCESS_DENIED, user(UserRoleType.LEADER), request, true);
        }
        service.cancelCompletion(user(UserRoleType.ADMIN), "20", request);
        assertEquals("TODO", task.getStatus());
    }

    // T032: 확인만 취소하면 DONE으로 돌아가고 완료 마감·스냅샷·계산기는 건드리지 않음
    @Test
    void cancelsOnlyReviewWithoutRecalculating() {
        ReflectionTestUtils.setField(task, "status", "REVIEWED");
        var request = new CancelTaskRequest(2L, UUID.randomUUID(), "31", null);
        service.cancelReview(user(UserRoleType.ADMIN), "20", request);
        assertEquals("DONE", task.getStatus());
        verifyNoInteractions(deadlines);
        var saved = ArgumentCaptor.forClass(TaskAction.class);
        verify(actions).saveAndFlush(saved.capture());
        assertEquals("CANCEL_REVIEW", saved.getValue().getAction());
        assertEquals(31L, saved.getValue().getTargetActionLogId());
        assertNull(saved.getValue().getCausedByActionLogId());
    }

    // T031: 담당자·열람 전용은 취소 불가이고 영역 리더의 다른 영역 조회도 취소 권한이 아님
    @Test
    void rejectsNonPrivilegedAndOutOfScopeUsers() {
        assertCode(ErrorCode.ACCESS_DENIED, user(UserRoleType.ASSIGNEE), request, true);
        assertCode(ErrorCode.ACCESS_DENIED, user(UserRoleType.VIEWER), request, true);
        var other = new AuthResponse.UserInfo("3", "a@example.com", "다른 영역 리더", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                        LeaderType.AREA, null, new AuthResponse.OrgUnitInfo("1", "조직"),
                        new AuthResponse.AreaInfo("9", "다른 영역"))));
        assertCode(ErrorCode.ACCESS_DENIED, other, request, true);
        ReflectionTestUtils.setField(org, "closed", true);
        service.cancelCompletion(other, "20", request);
        assertEquals("TODO", task.getStatus());
    }

    // 현재 유효 원본과 다른 대상·이미 취소된 원본은 충돌이고 이력을 추가하지 않음
    @Test
    void rejectsWrongOrAlreadyCancelledTarget() {
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN),
                new CancelTaskRequest(2L, UUID.randomUUID(), "31", null), true);
        when(actions.findCurrent(20L, "COMPLETE")).thenReturn(List.of());
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN), request, true);
        verify(actions, never()).saveAndFlush(any());
    }

    // 상태·버전·상시·보관·대체 오류에서는 상태·이력·계산 결과 모두 유지
    @Test
    void rejectsInvalidStateAndVersion() {
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN),
                new CancelTaskRequest(1L, UUID.randomUUID(), "30", null), true);
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN), request, false);
        ReflectionTestUtils.setField(task, "status", "TODO");
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN), request, true);
        ReflectionTestUtils.setField(task, "status", "DONE");
        ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.ALWAYS);
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN), request, true);
        ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.COURSE_START);
        ReflectionTestUtils.setField(task, "superseded", true);
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN), request, true);
        ReflectionTestUtils.setField(task, "superseded", false);
        ReflectionTestUtils.setField(course, "deletedAt", now);
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN), request, true);
        verifyNoInteractions(deadlines);
        verify(actions, never()).saveAndFlush(any());
    }

    // 계산 실패 시 원래 완료·확인을 보존하고 상태 변경 전에 중단
    @Test
    void calculationFailureLeavesOriginalStateAndHistory() {
        doThrow(new BusinessException(ErrorCode.CONFLICT)).when(deadlines).calculate(task);
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN), request, true);
        assertEquals("DONE", task.getStatus());
        verify(tasks, never()).flush();
        verify(actions, never()).saveAndFlush(any());
    }

    // 재전송은 상태가 달라져도 양쪽 원본 역할에 대한 현재 취소 권한을 재검사
    @Test
    void replayChecksLinkedOriginalRolesWithoutAddingHistory() {
        var original = TaskAction.cancel(completion, 3L, UserRoleType.ADMIN, request, null, now);
        ReflectionTestUtils.setField(original, "id", 40L);
        var linked = TaskAction.cancel(review, 3L, UserRoleType.ADMIN, request, 40L, now);
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(original));
        when(actions.findAllByCausedByActionLogId(40L)).thenReturn(List.of(linked));
        ReflectionTestUtils.setField(task, "status", "TODO");
        assertNotNull(service.cancelCompletion(user(UserRoleType.ADMIN), "20", request));
        assertCode(ErrorCode.ACCESS_DENIED, user(UserRoleType.LEADER), request, true);
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN),
                new CancelTaskRequest(3L, request.requestId(), "30", "취소"), true);
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN),
                new CancelTaskRequest(2L, request.requestId(), "31", "취소"), true);
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN),
                new CancelTaskRequest(2L, request.requestId(), "30", "변경"), true);
        assertCode(ErrorCode.CONFLICT, user(UserRoleType.ADMIN), request, false);
        verifyNoInteractions(deadlines);
        verify(actions, never()).saveAndFlush(any());
    }

    // 비로그인·ID 범위·대상 ID 범위·없는 업무 오류를 취소 전 검증
    @Test
    void rejectsInvalidAuthenticationAndIds() {
        assertCode(ErrorCode.UNAUTHENTICATED, null, request, true);
        assertCode(ErrorCode.VALIDATION_ERROR, user(UserRoleType.ADMIN),
                new CancelTaskRequest(2L, UUID.randomUUID(), "9223372036854775808", null), true);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.cancelCompletion(user(UserRoleType.ADMIN), "99", request)).getErrorCode());
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(BusinessException.class,
                () -> service.cancelCompletion(user(UserRoleType.ADMIN), "0", request)).getErrorCode());
    }

    // 조직 범위를 가진 현재 사용자 응답 생성
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo("3", "a@example.com", "처리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role,
                        role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                        role == UserRoleType.LEADER ? LeaderType.ORG_UNIT : null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null,
                        role == UserRoleType.ADMIN ? null : new AuthResponse.OrgUnitInfo("1", "조직"))));
    }

    // 취소 종류별 공통 오류 코드 검증
    private void assertCode(ErrorCode code, AuthResponse.UserInfo user, CancelTaskRequest request, boolean completion) {
        assertEquals(code, assertThrows(BusinessException.class, () -> {
            if (completion) {
                service.cancelCompletion(user, "20", request);
            } else {
                service.cancelReview(user, "20", request);
            }
        }).getErrorCode());
    }
}

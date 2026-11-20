package com.team1.portal.domain.task.service;

import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.DeadlineResult;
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
import com.team1.portal.domain.tag.entity.TemplateTag;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.mockito.ArgumentCaptor;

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
    private final TaskRecalculationService recalculation = mock(TaskRecalculationService.class);
    private final Instant now = Instant.parse("2027-04-01T00:00:00Z");
    private final TaskCancellationService service = new TaskCancellationService(
            tasks, courses, actions, new TaskReadPolicy(), reads, deadlines, recalculation, Clock.fixed(now, ZoneOffset.UTC), mock(TemplateManagementLock.class));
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






    // 리더가 완료 취소로 연결된 리더 확인을 해제하는 우회는 원자적으로 거부
    @Test
    void leaderCannotBypassReviewCancellationThroughCompletion() {
        ReflectionTestUtils.setField(task, "status", "REVIEWED");
        assertCode(ErrorCode.ACCESS_DENIED, user(UserRoleType.LEADER), request, true);
        assertEquals("REVIEWED", task.getStatus());
        verifyNoInteractions(deadlines);
        verify(actions, never()).saveAndFlush(any());
    }

    // 다른 기준으로 바뀐 완료 취소는 원본을 보존하고 유일한 현재 업무만 연결한다.
    @ParameterizedTest
    @EnumSource(value = ReferenceType.class, names = {"COURSE_END", "MONTH_END", "ALWAYS"})
    void cancelsChangedReferenceAndReplaysWithoutRebuilding(ReferenceType nextType) {
        var oldType = task.getReferenceTypeSnapshot();
        var oldTitle = task.getTitleSnapshot();
        var oldDeadline = task.getDeadlineAdjustment();
        ReflectionTestUtils.setField(task, "status", "REVIEWED");
        ReflectionTestUtils.setField(task.getTemplate(), "referenceType", nextType);
        var occurrences = new TaskScheduleCalculator().calculate(course.getStartDate(), course.getEndDate(),
                List.of(task.getTemplate()), Set.of());
        var successors = occurrences.stream().map(value -> new Task(course, task.getTemplate(),
                value.occurrence(), value.cycle(), value.offset(), value.deadline())).toList();
        for (int index = 0; index < successors.size(); index++) {
            ReflectionTestUtils.setField(successors.get(index), "id", 100L + index);
        }
        when(tasks.findAllLockedByCourseId(10L)).thenReturn(successors);
        when(recalculation.recalculateTemplate(10L, task.getTemplate())).thenAnswer(invocation -> {
            assertEquals("TODO", task.getStatus());
            assertTrue(task.isSuperseded());
            return new TaskRecalculationService.Result(0, 0, successors.size(), 0, 0, 0);
        });
        service.cancelCompletion(user(UserRoleType.ADMIN), "20", request);
        assertEquals(oldType, task.getReferenceTypeSnapshot());
        assertEquals(oldTitle, task.getTitleSnapshot());
        assertEquals(oldDeadline, task.getDeadlineAdjustment());
        assertEquals(successors.size() == 1 ? successors.getFirst().getId() : null, task.getSupersededByTaskId());
        assertTrue(successors.stream().allMatch(value -> "TODO".equals(value.getStatus()) && !value.isSuperseded()));
        var captured = ArgumentCaptor.forClass(TaskAction.class);
        verify(actions, times(2)).saveAndFlush(captured.capture());
        var saved = captured.getAllValues();
        assertEquals(List.of("CANCEL_COMPLETION", "CANCEL_REVIEW"), saved.stream().map(TaskAction::getAction).toList());
        assertEquals(30L, saved.getFirst().getTargetActionLogId());
        assertEquals(31L, saved.getLast().getTargetActionLogId());
        assertEquals(saved.getFirst().getId(), saved.getLast().getCausedByActionLogId());
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(saved.getFirst()));
        when(actions.findAllByCausedByActionLogId(saved.getFirst().getId())).thenReturn(List.of(saved.getLast()));
        service.cancelCompletion(user(UserRoleType.ADMIN), "20", request);
        verify(recalculation, times(1)).recalculateTemplate(10L, task.getTemplate());
        verify(actions, times(2)).saveAndFlush(any());
        verifyNoInteractions(deadlines);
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


    // 열람 전용·범위 밖 영역 리더의 취소를 거부하고 폐쇄 조직의 리더 취소는 허용
    @Test
    void rejectsViewerAndOutOfScopeUsers() {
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

    // 없는 대상·다른 업무 대상은 완료 취소와 확인 취소 모두 404이며 상태와 이력을 보존
    @Test
    void rejectsMissingOrOtherTaskTargetWithoutChanges() {
        var other = new TaskAction(99L, 3L, UserRoleType.ASSIGNEE,
                new CompleteTaskRequest(0L, UUID.randomUUID(), null), "{}", now);
        ReflectionTestUtils.setField(other, "id", 32L);
        when(actions.findById(32L)).thenReturn(Optional.of(other));
        for (boolean completionCancellation : List.of(true, false)) {
            ReflectionTestUtils.setField(task, "status", completionCancellation ? "DONE" : "REVIEWED");
            for (String targetId : List.of("32", "99")) {
                assertCode(ErrorCode.NOT_FOUND, user(UserRoleType.ADMIN),
                        new CancelTaskRequest(2L, UUID.randomUUID(), targetId, null), completionCancellation);
                assertEquals(completionCancellation ? "DONE" : "REVIEWED", task.getStatus());
                assertEquals(2L, task.getVersion());
            }
        }
        verifyNoInteractions(deadlines, reads);
        verify(tasks, never()).flush();
        verify(actions, never()).saveAndFlush(any());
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

    // 비활성 템플릿의 완료 취소는 현재 규칙을 반영한 뒤 대체 표시해 live TODO를 되살리지 않음
    @Test
    void inactiveTemplateCancellationRemainsSuperseded() {
        task.getTagNamesSnapshot().put(6L, "이전 태그");
        var tag = mock(TemplateTag.class);
        when(tag.getId()).thenReturn(7L);
        when(tag.getName()).thenReturn("현재 태그");
        task.getTemplate().getTags().add(tag);
        ReflectionTestUtils.setField(task.getTemplate(), "active", false);
        service.cancelCompletion(user(UserRoleType.ADMIN), "20", request);
        assertEquals("TODO", task.getStatus());
        assertTrue(task.isSuperseded());
        assertEquals(java.util.Map.of(7L, "현재 태그"), task.getTagNamesSnapshot());
        assertEquals("{\"old\":true}", completion.getTaskSnapshot());
        assertEquals(LocalDate.of(2027, 3, 1), task.getDueDate());
        verify(deadlines).calculate(task);
        verify(tasks, never()).saveAndFlush(any());
        verify(actions).saveAndFlush(any());
    }

    // 영역 이동 뒤 취소는 기존 영역 기록을 유지하고 활성 템플릿의 새 영역에 별도 TODO 생성
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void movedAreaCancellationPreservesOriginalAndCreatesOnlyWhenActive(boolean active) {
        var destination = new Area("NEXT", "새 영역", 0, true, false);
        ReflectionTestUtils.setField(destination, "id", 9L);
        ReflectionTestUtils.setField(task.getTemplate(), "area", destination);
        ReflectionTestUtils.setField(task.getTemplate(), "title", "새 영역 업무");
        ReflectionTestUtils.setField(task.getTemplate(), "active", active);
        when(tasks.saveAndFlush(any())).thenAnswer(invocation -> {
            Task created = invocation.getArgument(0);
            assertTrue(task.isSuperseded());
            assertEquals("TODO", task.getStatus());
            assertEquals(destination, created.getArea());
            assertEquals("새 영역 업무", created.getTitleSnapshot());
            assertEquals("TODO", created.getStatus());
            assertFalse(created.isSuperseded());
            assertEquals(LocalDate.of(2027, 3, 1), created.getDueDate());
            return created;
        });
        var originalAreaLeader = new AuthResponse.UserInfo(
                "3", "leader@example.com", "이전 영역 리더", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(
                        UserRoleType.LEADER, RoleScopeType.ORG_UNIT, LeaderType.AREA, null,
                        new AuthResponse.OrgUnitInfo("1", "조직"), new AuthResponse.AreaInfo("2", "영역")
                ))
        );
        service.cancelCompletion(originalAreaLeader, "20", request);
        assertEquals("업무", task.getTitleSnapshot());
        assertEquals(2L, task.getArea().getId());
        assertNull(task.getDueDate());
        if (active) {
            var order = inOrder(tasks);
            order.verify(tasks).flush();
            order.verify(tasks).saveAndFlush(any());
        } else {
            verify(tasks, never()).saveAndFlush(any());
        }
        verify(actions).saveAndFlush(any());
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

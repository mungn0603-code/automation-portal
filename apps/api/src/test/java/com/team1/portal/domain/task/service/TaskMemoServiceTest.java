package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CreateTaskMemoRequest;
import com.team1.portal.domain.task.dto.TaskActionQuery;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskMemo;
import com.team1.portal.domain.task.repository.TaskMemoRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TaskMemoServiceTest {

    private final TaskRepository tasks = mock(TaskRepository.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final TaskMemoRepository memos = mock(TaskMemoRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final TaskReadService reads = mock(TaskReadService.class);
    private final Instant now = Instant.parse("2026-11-09T01:00:00Z");
    private final CreateTaskMemoRequest request = new CreateTaskMemoRequest(UUID.randomUUID(), "메모");
    private final TaskMemoService service = new TaskMemoService(
            tasks, courses, assignments, memos, users, reads, new TaskReadPolicy(),
            Clock.fixed(now, ZoneOffset.UTC)
    );
    private Course course;
    private Task task;
    private User actor;
    private TaskMemo original;

    // 실제 상시 업무·원본 메모를 만들고 현재 잠금 조회와 UUID 재전송 결과 준비
    @BeforeEach
    void setUp() {
        var business = new Business("사업", 0, true);
        var org = new OrgUnit("조직", 0, true, false);
        var area = new Area("A", "영역", 0, true, false);
        ReflectionTestUtils.setField(org, "id", 1L);
        ReflectionTestUtils.setField(area, "id", 2L);
        course = new Course(business, org, new CreateCourseRequest(
                "1", "C1", "1", "과정", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), null, List.of()
        ));
        ReflectionTestUtils.setField(course, "id", 10L);
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "2", "T1", "상시 업무", null, ReferenceType.ALWAYS,
                null, null, null, null, null, null, false, 0, List.of(), List.of()
        ));
        task = new Task(course, template, 0, null, null, null);
        ReflectionTestUtils.setField(task, "id", 20L);
        actor = new User("member@example.com", "작성자", UserStatus.ACTIVE, org);
        ReflectionTestUtils.setField(actor, "id", 7L);
        original = new TaskMemo(20L, actor, UserRoleType.ADMIN, request, now.minusSeconds(30));
        ReflectionTestUtils.setField(original, "id", 100L);
        when(tasks.findCourseId(20L)).thenReturn(Optional.of(10L));
        when(courses.findLockedById(10L)).thenReturn(Optional.of(course));
        when(tasks.findLockedById(20L)).thenReturn(Optional.of(task));
        when(memos.findByRequestId(request.requestId())).thenReturn(Optional.of(original));
        when(assignments.existsByCourse_IdAndArea_IdAndUser_Id(10L, 2L, 7L)).thenReturn(true);
    }

    // 저장 후 보관·대체되어도 현재 권한이 있으면 기존 메모를 상태 변경 없이 재전송
    @Test
    void replaysExistingMemoAfterArchiveOrSupersession() {
        var admin = user(UserRoleType.ADMIN);
        for (boolean archived : List.of(false, true)) {
            ReflectionTestUtils.setField(course, "deletedAt", archived ? now : null);
            ReflectionTestUtils.setField(task, "superseded", !archived);

            var result = service.add(admin, "20", request);

            assertFalse(result.created());
            assertEquals("100", result.response().memo().id());
            assertEquals(original.getCreatedAt(), result.response().memo().createdAt());
            assertEquals(original.getContent(), result.response().memo().content());
            assertEquals(0, task.getVersion());
        }
        verify(reads, times(2)).readableTask(admin, task);
        verify(memos, never()).saveAndFlush(any());
    }

    // 현재 작성 범위가 남아 있어도 조회 권한을 잃으면 기존 메모를 반환하지 않음
    @Test
    void replayChecksCurrentReadPermissionBeforeReturningOriginal() {
        var assignee = user(UserRoleType.ASSIGNEE);
        ReflectionTestUtils.setField(course, "deletedAt", now);
        when(reads.readableTask(assignee, task)).thenThrow(new BusinessException(ErrorCode.ACCESS_DENIED));

        var error = assertThrows(BusinessException.class, () -> service.add(assignee, "20", request));

        assertEquals(ErrorCode.ACCESS_DENIED, error.getErrorCode());
        verify(reads).readableTask(assignee, task);
        verify(memos, never()).saveAndFlush(any());
    }

    // 작성 역할 또는 현재 배정을 잃으면 UUID가 같아도 원본 조회 전에 거부
    @Test
    void replayStillRequiresCurrentWritingRoleAndAssignment() {
        var error = assertThrows(BusinessException.class,
                () -> service.add(user(UserRoleType.VIEWER), "20", request));
        assertEquals(ErrorCode.ACCESS_DENIED, error.getErrorCode());

        when(assignments.existsByCourse_IdAndArea_IdAndUser_Id(10L, 2L, 7L)).thenReturn(false);
        var unassigned = assertThrows(BusinessException.class,
                () -> service.add(user(UserRoleType.ASSIGNEE), "20", request));
        assertEquals(ErrorCode.ACCESS_DENIED, unassigned.getErrorCode());
        verifyNoInteractions(memos, reads);
    }

    // 보관 상태에서도 다른 내용의 UUID 재사용은 기존 요청 검사에서 충돌로 거부
    @Test
    void rejectsChangedRequestBeforeNewWriteStateCheck() {
        ReflectionTestUtils.setField(course, "deletedAt", now);
        var changed = new CreateTaskMemoRequest(request.requestId(), "다른 내용");

        var error = assertThrows(BusinessException.class,
                () -> service.add(user(UserRoleType.ADMIN), "20", changed));

        assertEquals(ErrorCode.CONFLICT, error.getErrorCode());
        verify(memos).findByRequestId(request.requestId());
        verifyNoInteractions(reads);
        verify(memos, never()).saveAndFlush(any());
    }

    // 새 요청에는 상시 여부·대체·보관 제한을 그대로 적용
    @Test
    void newMemoStillRejectsArchivedSupersededOrRegularTask() {
        when(memos.findByRequestId(request.requestId())).thenReturn(Optional.empty());
        for (String state : List.of("ARCHIVED", "SUPERSEDED", "REGULAR")) {
            ReflectionTestUtils.setField(course, "deletedAt", state.equals("ARCHIVED") ? now : null);
            ReflectionTestUtils.setField(task, "superseded", state.equals("SUPERSEDED"));
            ReflectionTestUtils.setField(task, "referenceTypeSnapshot", state.equals("REGULAR")
                    ? ReferenceType.COURSE_START : ReferenceType.ALWAYS);

            var error = assertThrows(BusinessException.class,
                    () -> service.add(user(UserRoleType.ADMIN), "20", request));

            assertEquals(ErrorCode.CONFLICT, error.getErrorCode());
        }
        verifyNoInteractions(reads);
        verify(memos, never()).saveAndFlush(any());
    }

    // 신규 저장의 실제 작성자·시각과 최초 생성 구분을 유지하며 업무 version은 변경하지 않음
    @Test
    void newMemoStoresActorAndTimeWithoutChangingTaskVersion() {
        when(memos.findByRequestId(request.requestId())).thenReturn(Optional.empty());
        when(users.getReferenceById(7L)).thenReturn(actor);
        when(memos.saveAndFlush(any(TaskMemo.class))).thenAnswer(invocation -> {
            TaskMemo saved = invocation.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", 101L);
            return saved;
        });

        var result = service.add(user(UserRoleType.ADMIN), "20", request);

        assertTrue(result.created());
        assertEquals("101", result.response().memo().id());
        assertEquals("7", result.response().memo().actor().id());
        assertEquals(UserRoleType.ADMIN, result.response().memo().actor().role());
        assertEquals(now, result.response().memo().createdAt());
        assertEquals(0, task.getVersion());
        verifyNoInteractions(reads);
    }

    // 목록 권한 검사에서 받은 업무를 재사용하고 메모의 작성 정보와 페이지를 반환
    @Test
    void listsMemosUsingAuthorizedTaskWithoutDetailOrSecondLookup() {
        var admin = user(UserRoleType.ADMIN);
        when(reads.readableTask(admin, "20"))
                .thenReturn(new TaskReadService.AuthorizedTask(task, List.of()));
        when(memos.findByTaskIdOrderByCreatedAtDescIdDesc(20L, PageRequest.of(0, 20)))
                .thenReturn(new PageImpl<>(List.of(original)));

        var result = service.list(admin, "20", new TaskActionQuery(0, 20));

        assertEquals(1, result.totalElements());
        assertEquals("100", result.items().getFirst().id());
        assertEquals(original.getContent(), result.items().getFirst().content());
        verify(reads, never()).detail(any(), any());
        verifyNoInteractions(tasks);
    }

    // 목록 권한 거부와 일반 업무 충돌은 메모 조회 전에 처리
    @Test
    void listRejectsUnreadableOrRegularTaskBeforeLoadingMemos() {
        var admin = user(UserRoleType.ADMIN);
        when(reads.readableTask(admin, "20")).thenThrow(new BusinessException(ErrorCode.ACCESS_DENIED));
        var denied = assertThrows(BusinessException.class,
                () -> service.list(admin, "20", new TaskActionQuery(0, 20)));
        assertEquals(ErrorCode.ACCESS_DENIED, denied.getErrorCode());

        doReturn(new TaskReadService.AuthorizedTask(task, List.of()))
                .when(reads).readableTask(admin, "20");
        ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.COURSE_START);
        var conflict = assertThrows(BusinessException.class,
                () -> service.list(admin, "20", new TaskActionQuery(0, 20)));
        assertEquals(ErrorCode.CONFLICT, conflict.getErrorCode());
        verifyNoInteractions(memos, tasks);
    }

    // 같은 사용자 ID로 현재 역할이 바뀐 재전송 상황 구성
    private AuthResponse.UserInfo user(UserRoleType role) {
        var org = new AuthResponse.OrgUnitInfo("1", "조직");
        return new AuthResponse.UserInfo("7", actor.getEmail(), actor.getName(), UserStatus.ACTIVE,
                org, List.of(), List.of(new AuthResponse.RoleInfo(
                        role, role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                        null, null, role == UserRoleType.ADMIN ? null : org
                )));
    }
}

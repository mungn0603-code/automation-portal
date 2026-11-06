package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.CompleteTaskRequest;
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
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TaskCompletionServiceTest {
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final TaskActionRepository actions = mock(TaskActionRepository.class);
    private final TaskReadService reads = mock(TaskReadService.class);
    private final ObjectMapper mapper = mock(ObjectMapper.class);
    private final Instant now = Instant.parse("2027-04-01T00:00:00Z");
    private final TaskCompletionService service = new TaskCompletionService(
            tasks, courses, assignments, actions, new TaskReadPolicy(), reads,
            Clock.fixed(now, ZoneOffset.UTC), mapper
    );
    private Course course;
    private Task task;
    private Area area;
    private OrgUnit org;
    private final CompleteTaskRequest request = new CompleteTaskRequest(0L, UUID.randomUUID(), " 메모 ");

    // 종료일이 지난 일반 업무와 현재 공동 담당 배정 준비
    @BeforeEach
    void setUp() {
        var business = new Business("사업", 0, true);
        org = new OrgUnit("조직", 0, true, false);
        area = new Area("A", "영역", 0, true, true);
        ReflectionTestUtils.setField(org, "id", 1L);
        ReflectionTestUtils.setField(area, "id", 2L);
        course = new Course(business, org, new CreateCourseRequest("1", "C1", "1", "과정",
                LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 31), null, List.of()));
        ReflectionTestUtils.setField(course, "id", 10L);
        var template = new TaskTemplate(business, area, new CreateTemplateRequest("1", "2", "T1", "업무",
                null, ReferenceType.COURSE_START, 0, null, null, null, null, null, false, 0, List.of(), List.of()));
        task = new Task(course, template, 0, null, 0, null);
        ReflectionTestUtils.setField(task, "id", 20L);
        when(tasks.findCourseId(20L)).thenReturn(Optional.of(10L));
        when(courses.findLockedById(10L)).thenReturn(Optional.of(course));
        when(tasks.findLockedById(20L)).thenReturn(Optional.of(task));
        when(reads.detail(any(), eq("20"))).thenReturn(new TaskResponse(null));
        when(mapper.writeValueAsString(any())).thenReturn("{}");
        var assignee = new User("a@example.com", "담당자", UserStatus.ACTIVE, org);
        ReflectionTestUtils.setField(assignee, "id", 3L);
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(10L)))
                .thenReturn(List.of(new CourseAssignee(course, area, assignee)));
    }

    // T013·T033: 공동 담당의 한 명 완료와 실제 처리자·역할·Clock 시각·메모 보존
    // 완료 시 처리자, 시각, 메모 저장 - 세 값이 모두 기록됨
    // 같은 영역 담당자 2명 중 1명이 완료 - 할 일 완료, 처리자 기록
    @Test
    void completesAssignedTaskAndPreservesActualActor() {
        service.complete(user(role(UserRoleType.ASSIGNEE, null, null)), "20", request);
        assertEquals("DONE", task.getStatus());
        var saved = ArgumentCaptor.forClass(TaskAction.class);
        verify(actions).saveAndFlush(saved.capture());
        assertEquals(3L, saved.getValue().getActorId());
        assertEquals(UserRoleType.ASSIGNEE, saved.getValue().getActorRole());
        assertEquals(now, saved.getValue().getCreatedAt());
        assertEquals("메모", saved.getValue().getMemo());
        assertEquals("{}", saved.getValue().getTaskSnapshot());
        var order = inOrder(courses, tasks, actions);
        order.verify(courses).findLockedById(10L);
        order.verify(tasks).findLockedById(20L);
        order.verify(actions).findByRequestId(request.requestId());
        order.verify(tasks).flush();
        order.verify(actions).saveAndFlush(any());
    }

    // T024: 조회 가능한 다른 영역도 배정되지 않았으면 완료 거부
    // 담당자가 다른 사람에게 배정된 할 일을 완료 API로 직접 호출 - 거부 (화면에서 숨긴 것과 별개로 서버에서 막음)
    @Test
    void rejectsUnassignedAndViewerUsers() {
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(anyList())).thenReturn(List.of());
        assertCode(ErrorCode.ACCESS_DENIED, user(role(UserRoleType.ASSIGNEE, null, null)), request);
        assertCode(ErrorCode.ACCESS_DENIED, user(role(UserRoleType.VIEWER, null, null)), request);
        verify(actions, never()).saveAndFlush(any());
        assertEquals("TODO", task.getStatus());
    }

    // T034: 허용된 리더의 대리 완료와 복수 역할의 관리자 우선 기록
    // 리더가 담당자 대신 완료 - 성공, 처리자는 리더로 기록
    @Test
    void recordsLeaderOrAdminForDelegatedCompletion() {
        service.complete(user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null)), "20", request);
        var saved = ArgumentCaptor.forClass(TaskAction.class);
        verify(actions).saveAndFlush(saved.capture());
        assertEquals(UserRoleType.LEADER, saved.getValue().getActorRole());
    }

    // 복수 역할 사용자의 완료 기록에 가장 높은 허용 역할 기록
    @Test
    void adminTakesPrecedenceOverAssigneeRole() {
        service.complete(user(role(UserRoleType.ASSIGNEE, null, null), role(UserRoleType.ADMIN, null, null)),
                "20", request);
        var saved = ArgumentCaptor.forClass(TaskAction.class);
        verify(actions).saveAndFlush(saved.capture());
        assertEquals(UserRoleType.ADMIN, saved.getValue().getActorRole());
    }

    // 영역 리더는 사용자 담당 영역이 아니라 역할에 지정된 영역만 대리 완료
    @Test
    void areaLeaderCannotCompleteOtherAreaInOwnOrganization() {
        assertCode(ErrorCode.ACCESS_DENIED, user(role(UserRoleType.LEADER, LeaderType.AREA,
                new AuthResponse.AreaInfo("9", "다른 지정 영역"))), request);
        service.complete(user(role(UserRoleType.LEADER, LeaderType.AREA,
                new AuthResponse.AreaInfo("2", "지정 영역"))), "20", request);
        assertEquals("DONE", task.getStatus());
    }

    // 폐쇄 조직은 리더 대리 완료만 허용하고 담당자는 실제 배정이 있어도 거부
    @Test
    void closedOrganizationRequiresLeaderOrAdmin() {
        ReflectionTestUtils.setField(org, "closed", true);
        assertCode(ErrorCode.ACCESS_DENIED, user(role(UserRoleType.ASSIGNEE, null, null)), request);
        service.complete(user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null)), "20", request);
        assertEquals("DONE", task.getStatus());
    }

    // 같은 요청은 상태·버전이 달라져도 현재 권한 검사 후 중복 저장 없이 반환
    @Test
    void replaysSameRequestBeforeCheckingVersionOrStatus() {
        var user = user(role(UserRoleType.ADMIN, null, null));
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(
                new TaskAction(20L, 3L, UserRoleType.ADMIN, request, "{}", now)));
        ReflectionTestUtils.setField(task, "status", "DONE");
        ReflectionTestUtils.setField(task, "version", 5L);
        service.complete(user, "20", request);
        verify(actions, never()).saveAndFlush(any());
        verify(tasks, never()).flush();
    }

    // 동일 UUID를 다른 사용자·버전·메모·대상에 재사용하면 충돌
    @Test
    void rejectsChangedRequestReuse() {
        var user = user(role(UserRoleType.ADMIN, null, null));
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(
                new TaskAction(20L, 3L, UserRoleType.ADMIN, request, "{}", now)));
        assertCode(ErrorCode.CONFLICT, user, new CompleteTaskRequest(1L, request.requestId(), request.memo()));
        assertCode(ErrorCode.CONFLICT, user, new CompleteTaskRequest(0L, request.requestId(), "다른 내용"));
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(
                new TaskAction(99L, 3L, UserRoleType.ADMIN, request, "{}", now)));
        assertCode(ErrorCode.CONFLICT, user, request);
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(
                new TaskAction(20L, 99L, UserRoleType.ADMIN, request, "{}", now)));
        assertCode(ErrorCode.CONFLICT, user, request);
        verify(actions, never()).saveAndFlush(any());
    }

    // 재전송이라도 현재 배정·역할을 잃었으면 원래 성공 결과를 재사용하지 못함
    @Test
    void replayDoesNotBypassCurrentPermission() {
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(anyList())).thenReturn(List.of());
        assertCode(ErrorCode.ACCESS_DENIED, user(role(UserRoleType.ASSIGNEE, null, null)), request);
        verifyNoInteractions(actions);
    }

    // 오래된 버전·완료 상태·상시·대체·보관은 상태와 이력 변경 없이 충돌
    @Test
    void rejectsStaleVersionAndUnavailableStates() {
        var user = user(role(UserRoleType.ADMIN, null, null));
        assertCode(ErrorCode.CONFLICT, user, new CompleteTaskRequest(1L, UUID.randomUUID(), null));
        ReflectionTestUtils.setField(task, "status", "DONE");
        assertCode(ErrorCode.CONFLICT, user, request);
        ReflectionTestUtils.setField(task, "status", "TODO");
        ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.ALWAYS);
        assertCode(ErrorCode.CONFLICT, user, request);
        ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.COURSE_START);
        ReflectionTestUtils.setField(task, "superseded", true);
        assertCode(ErrorCode.CONFLICT, user, request);
        ReflectionTestUtils.setField(task, "superseded", false);
        ReflectionTestUtils.setField(course, "deletedAt", now);
        assertCode(ErrorCode.CONFLICT, user, request);
        verify(actions, never()).saveAndFlush(any());
    }

    // 다른 업무와 동시에 같은 UUID를 저장한 DB 고유 제약 충돌도 409로 변환
    @Test
    void mapsConcurrentRequestIdCollision() {
        doThrow(new DataIntegrityViolationException("요청 중복", new ConstraintViolationException(
                "중복", new SQLException(), "task_action_logs_request_id_key")))
                .when(actions).saveAndFlush(any());
        assertCode(ErrorCode.CONFLICT, user(role(UserRoleType.ADMIN, null, null)), request);
    }

    // 인증·없는 업무·잘못된 ID는 상태 변경 전에 공통 오류 반환
    @Test
    void rejectsAuthenticationAndInvalidIds() {
        assertCode(ErrorCode.UNAUTHENTICATED, null, request);
        var pending = new AuthResponse.UserInfo("3", "a@example.com", "대기", UserStatus.PENDING,
                null, List.of(), List.of());
        assertCode(ErrorCode.APPROVAL_REQUIRED, pending, request);
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.complete(user(role(UserRoleType.ADMIN, null, null)), "99", request)).getErrorCode());
        var error = assertThrows(BusinessException.class,
                () -> service.complete(user(role(UserRoleType.ADMIN, null, null)), "bad", request));
        assertEquals("taskId", error.getFieldErrors().getFirst().field());
    }

    // 실제 조직과 영역을 가진 현재 활성 사용자 응답 생성
    private AuthResponse.UserInfo user(AuthResponse.RoleInfo... roles) {
        return new AuthResponse.UserInfo("3", "a@example.com", "처리자", UserStatus.ACTIVE,
                new AuthResponse.OrgUnitInfo("1", "조직"),
                List.of(new AuthResponse.AreaInfo("2", "담당 영역")), List.of(roles));
    }

    // 현재 역할·조직·리더 지정 영역 구성
    private AuthResponse.RoleInfo role(UserRoleType role, LeaderType type, AuthResponse.AreaInfo leaderArea) {
        return new AuthResponse.RoleInfo(role, role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                type, role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null,
                role == UserRoleType.ADMIN ? null : new AuthResponse.OrgUnitInfo("1", "조직"), leaderArea);
    }

    // 완료 호출의 공통 오류 코드 검증
    private void assertCode(ErrorCode code, AuthResponse.UserInfo user, CompleteTaskRequest request) {
        assertEquals(code, assertThrows(BusinessException.class,
                () -> service.complete(user, "20", request)).getErrorCode());
    }
}

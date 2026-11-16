package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.BulkReviewTaskRequest;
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
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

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

class TaskReviewServiceTest {

    private final TaskRepository tasks = mock(TaskRepository.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final TaskActionRepository actions = mock(TaskActionRepository.class);
    private final TaskReadService reads = mock(TaskReadService.class);
    private final Instant now = Instant.parse("2027-04-01T00:00:00Z");
    private final TaskReviewService service = new TaskReviewService(
            tasks, courses, actions, new TaskReadPolicy(), reads, Clock.fixed(now, ZoneOffset.UTC)
    );
    private final ReviewTaskRequest request = new ReviewTaskRequest(1L, UUID.randomUUID(), " 확인 ");
    private Task task;
    private Course course;
    private OrgUnit org;

    // 종료일이 지나도 확인할 수 있는 DONE 업무와 현재 버전 준비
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
                "1", "2", "T1", "확인 업무", null, ReferenceType.COURSE_START, 0, null, null,
                null, null, null, true, 0, List.of(), List.of()));
        task = new Task(course, template, 0, null, 0, null);
        ReflectionTestUtils.setField(task, "id", 20L);
        ReflectionTestUtils.setField(task, "status", "DONE");
        ReflectionTestUtils.setField(task, "version", 1L);
        when(tasks.findCourseId(20L)).thenReturn(Optional.of(10L));
        when(courses.findLockedById(10L)).thenReturn(Optional.of(course));
        when(tasks.findLockedById(20L)).thenReturn(Optional.of(task));
        when(reads.detail(any(), eq("20"))).thenReturn(new TaskResponse(null));
    }

    // 확인 필요 여부와 별개인 상태·버전·상시·보관·대체 제한은 각각 독립 검증한다.
    @ParameterizedTest
    @ValueSource(strings = {"TODO", "REVIEWED", "stale", "always", "archived", "superseded"})
    void rejectsUnreviewableStateWithoutChangingTask(String condition) {
        var body = request;
        switch (condition) {
            case "TODO", "REVIEWED" -> ReflectionTestUtils.setField(task, "status", condition);
            case "stale" -> body = new ReviewTaskRequest(0L, UUID.randomUUID(), null);
            case "always" -> ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.ALWAYS);
            case "archived" -> ReflectionTestUtils.setField(course, "deletedAt", now);
            case "superseded" -> ReflectionTestUtils.setField(task, "superseded", true);
        }
        String before = task.getStatus();
        assertCode(ErrorCode.CONFLICT, user(role(UserRoleType.ADMIN, null, null, null)), body);
        assertEquals(before, task.getStatus());
        verify(tasks, never()).flush();
        verify(actions, never()).saveAndFlush(any());
    }

    // 미인증·비활성 계정은 승인 대기 사례와 분리해 저장소 접근 전에 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"missing", "inactive"})
    void rejectsMissingOrInactiveAccount(String condition) {
        var actor = condition.equals("missing") ? null
                : new AuthResponse.UserInfo("3", "a@example.com", "사용자", UserStatus.INACTIVE,
                        null, List.of(), List.of());
        assertCode(condition.equals("missing") ? ErrorCode.UNAUTHENTICATED : ErrorCode.ACCOUNT_INACTIVE,
                actor, request);
        verifyNoInteractions(tasks, courses, actions, reads);
    }

    // 잘못된 형식·범위의 업무 ID와 존재하지 않는 업무를 구분한다.
    @ParameterizedTest
    @ValueSource(strings = {"bad", "0", "9223372036854775808", "99"})
    void rejectsInvalidOrMissingTask(String taskId) {
        var actor = user(role(UserRoleType.ADMIN, null, null, null));
        var error = assertThrows(BusinessException.class, () -> service.review(actor, taskId, request));
        assertEquals(taskId.equals("99") ? ErrorCode.NOT_FOUND : ErrorCode.VALIDATION_ERROR,
                error.getErrorCode());
        verify(actions, never()).saveAndFlush(any());
    }

    // 타 조직이어도 지정 영역 리더는 확인 가능하며 사용자 담당 영역과 구분
    @Test
    void allowsAreaLeaderForDesignatedAreaInAnotherOrganization() {
        service.review(user(role(UserRoleType.LEADER, LeaderType.AREA, "9", "2")), "20", request);
        assertEquals("REVIEWED", task.getStatus());
    }

    // 폐쇄 조직은 다른 조직 실제 리더에게 허용하되 열람 전용은 제외
    @Test
    void allowsActualLeaderForClosedOrganization() {
        ReflectionTestUtils.setField(org, "closed", true);
        assertCode(ErrorCode.ACCESS_DENIED, user(role(UserRoleType.VIEWER, null, "1", null)), request);
        service.review(user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "9", null)), "20", request);
        assertEquals("REVIEWED", task.getStatus());
    }

    // 복수 역할에서 관리자를 우선 기록
    @Test
    void recordsAdminBeforeLeaderRole() {
        service.review(user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1", null),
                role(UserRoleType.ADMIN, null, null, null)), "20", request);
        var saved = ArgumentCaptor.forClass(TaskAction.class);
        verify(actions).saveAndFlush(saved.capture());
        assertEquals(UserRoleType.ADMIN, saved.getValue().getActorRole());
    }

    // 최초 요청의 재전송은 현재 상태를 반환하며 권한이 사라지면 거부
    @Test
    void replaysSameReviewWithoutChangingVersionOrHistory() {
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(
                TaskAction.review(20L, 3L, UserRoleType.ADMIN, request, now)));
        ReflectionTestUtils.setField(task, "status", "REVIEWED");
        ReflectionTestUtils.setField(task, "version", 2L);
        assertNotNull(service.review(user(role(UserRoleType.ADMIN, null, null, null)), "20", request));
        assertCode(ErrorCode.ACCESS_DENIED, user(role(UserRoleType.ASSIGNEE, null, "1", null)), request);
        verify(tasks, never()).flush();
        verify(actions, never()).saveAndFlush(any());
    }

    // 다른 사용자·대상·메모·버전·완료 작업에 쓴 UUID는 확인에 재사용 불가
    @Test
    void rejectsChangedRequestAndCompletionUuid() {
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        var existing = TaskAction.review(20L, 3L, UserRoleType.ADMIN, request, now);
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(existing));
        assertCode(ErrorCode.CONFLICT, admin, new ReviewTaskRequest(2L, request.requestId(), "확인"));
        assertCode(ErrorCode.CONFLICT, admin, new ReviewTaskRequest(1L, request.requestId(), "변경"));
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(
                TaskAction.review(99L, 3L, UserRoleType.ADMIN, request, now)));
        assertCode(ErrorCode.CONFLICT, admin, request);
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(
                TaskAction.review(20L, 99L, UserRoleType.ADMIN, request, now)));
        assertCode(ErrorCode.CONFLICT, admin, request);
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(new TaskAction(
                20L, 3L, UserRoleType.ADMIN,
                new CompleteTaskRequest(1L, request.requestId(), "확인"), "{}", now)));
        assertCode(ErrorCode.CONFLICT, admin, request);
    }

    // 다른 업무가 같은 UUID를 동시에 저장하면 공통 충돌로 변환
    @Test
    void mapsConcurrentRequestIdCollision() {
        doThrow(new DataIntegrityViolationException("요청 중복", new ConstraintViolationException(
                "중복", new SQLException(), "task_action_logs_request_id_key")))
                .when(actions).saveAndFlush(any());
        assertCode(ErrorCode.CONFLICT, user(role(UserRoleType.ADMIN, null, null, null)), request);
    }

    // 요청 역순과 무관하게 과정 잠금을 정렬하며 동일 요청은 이력을 추가하지 않는다.
    @Test
    void bulkLocksCoursesBeforeWritesAndPreservesRequestOrderOnReplay() {
        var other = mock(Task.class);
        var otherCourse = mock(Course.class);
        when(tasks.findCourseId(30L)).thenReturn(Optional.of(5L));
        when(courses.findLockedById(5L)).thenReturn(Optional.of(otherCourse));
        when(tasks.findLockedById(30L)).thenReturn(Optional.of(other));
        var otherRequest = new ReviewTaskRequest(4L, UUID.randomUUID(), null);
        when(actions.findByRequestId(otherRequest.requestId())).thenReturn(Optional.of(
                TaskAction.review(30L, 3L, UserRoleType.ADMIN, otherRequest, now)));
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(
                TaskAction.review(20L, 3L, UserRoleType.ADMIN, request, now)));
        var firstInfo = mock(TaskResponse.TaskInfo.class);
        var secondInfo = mock(TaskResponse.TaskInfo.class);
        when(reads.infos(any(), eq(List.of(task, other)))).thenReturn(List.of(firstInfo, secondInfo));
        var batch = new BulkReviewTaskRequest(List.of(
                new BulkReviewTaskRequest.Item("20", 1L, request.requestId(), " 확인 "),
                new BulkReviewTaskRequest.Item("30", 4L, otherRequest.requestId(), null)));

        var result = service.reviewBulk(user(role(UserRoleType.ADMIN, null, null, null)), batch);
        assertEquals(List.of(firstInfo, secondInfo), result.items());

        var order = inOrder(courses, tasks);
        order.verify(courses).findLockedById(5L);
        order.verify(courses).findLockedById(10L);
        order.verify(tasks).findLockedById(20L);
        verify(actions, never()).saveAndFlush(any());
        verify(tasks).findCourseId(20L);
        verify(tasks).findCourseId(30L);
        verify(courses).findLockedById(5L);
        verify(courses).findLockedById(10L);
        verify(tasks).findLockedById(30L);
        verify(reads).infos(any(), eq(List.of(task, other)));
        verify(reads, never()).detail(any(), anyString());
    }

    // 재전송도 보관된 과정의 현재 조회 권한을 검사해 일괄 응답에 노출하지 않는다.
    @Test
    void bulkReplayRequiresCurrentReadPermission() {
        ReflectionTestUtils.setField(course, "deletedAt", now);
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(
                TaskAction.review(20L, 3L, UserRoleType.LEADER, request, now)));
        var batch = new BulkReviewTaskRequest(List.of(
                new BulkReviewTaskRequest.Item("20", 1L, request.requestId(), " 확인 ")));

        var error = assertThrows(BusinessException.class, () -> service.reviewBulk(
                user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1", null)), batch));

        assertEquals(ErrorCode.ACCESS_DENIED, error.getErrorCode());
        assertEquals("items[0]", error.getFieldErrors().getFirst().field());
        verify(reads, never()).infos(any(), anyList());
        verify(actions, never()).saveAndFlush(any());
    }

    // 사전 조회·과정 잠금·업무 잠금·상태 충돌 모두 실패한 두 번째 항목을 식별한다.
    @ParameterizedTest
    @ValueSource(strings = {"courseId", "courseLock", "taskLock", "conflict"})
    void bulkIdentifiesFailedItemWithoutChangingErrorCode(String failure) {
        when(actions.findByRequestId(request.requestId())).thenReturn(Optional.of(
                TaskAction.review(20L, 3L, UserRoleType.ADMIN, request, now)));
        if (!failure.equals("courseId")) {
            when(tasks.findCourseId(30L)).thenReturn(Optional.of(5L));
        }
        if (!failure.equals("courseLock")) {
            when(courses.findLockedById(5L)).thenReturn(Optional.of(course));
        }
        if (failure.equals("conflict")) {
            when(tasks.findLockedById(30L)).thenReturn(Optional.of(task));
        }
        var batch = new BulkReviewTaskRequest(List.of(
                new BulkReviewTaskRequest.Item("20", 1L, request.requestId(), " 확인 "),
                new BulkReviewTaskRequest.Item("30", 999L, UUID.randomUUID(), null)));

        var error = assertThrows(BusinessException.class, () -> service.reviewBulk(
                user(role(UserRoleType.ADMIN, null, null, null)), batch));

        assertEquals(failure.equals("conflict") ? ErrorCode.CONFLICT : ErrorCode.NOT_FOUND,
                error.getErrorCode());
        assertEquals("items[1]", error.getFieldErrors().getFirst().field());
        assertEquals(error.getMessage(), error.getFieldErrors().getFirst().message());
        verify(reads, never()).infos(any(), anyList());
        verify(actions, never()).saveAndFlush(any());
    }

    // 중복 업무·UUID 묶음은 과정 잠금이나 업무 변경 전에 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"taskId", "requestId"})
    void bulkRejectsDuplicateTasksAndRequestIdsBeforeLocking(String duplicate) {
        var first = new BulkReviewTaskRequest.Item("20", 1L, request.requestId(), null);
        var second = new BulkReviewTaskRequest.Item(duplicate.equals("taskId") ? "20" : "30", 1L,
                duplicate.equals("requestId") ? request.requestId() : UUID.randomUUID(), null);
        var error = assertThrows(BusinessException.class, () -> service.reviewBulk(
                user(role(UserRoleType.ADMIN, null, null, null)),
                new BulkReviewTaskRequest(List.of(first, second))));
        assertEquals(ErrorCode.VALIDATION_ERROR, error.getErrorCode());
        verify(tasks, never()).findCourseId(anyLong());
        verify(actions, never()).saveAndFlush(any());
    }

    // 현재 활성 사용자와 담당 영역을 가진 세션 응답 생성
    private AuthResponse.UserInfo user(AuthResponse.RoleInfo... roles) {
        return new AuthResponse.UserInfo("3", "a@example.com", "처리자", UserStatus.ACTIVE,
                new AuthResponse.OrgUnitInfo("1", "조직"),
                List.of(new AuthResponse.AreaInfo("9", "다른 담당 영역")), List.of(roles));
    }

    // 조직·영역 리더의 지정 범위를 사용자 담당 영역과 독립 구성
    private AuthResponse.RoleInfo role(UserRoleType type, LeaderType leaderType, String orgId, String areaId) {
        return new AuthResponse.RoleInfo(type, type == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                leaderType, type == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null,
                orgId == null ? null : new AuthResponse.OrgUnitInfo(orgId, "조직"),
                areaId == null ? null : new AuthResponse.AreaInfo(areaId, "지정 영역"));
    }

    // 확인 요청에서 발생한 공통 오류 코드를 검증
    private void assertCode(ErrorCode code, AuthResponse.UserInfo user, ReviewTaskRequest request) {
        assertEquals(code, assertThrows(BusinessException.class,
                () -> service.review(user, "20", request)).getErrorCode());
    }
}

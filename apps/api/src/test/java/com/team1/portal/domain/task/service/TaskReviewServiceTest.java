package com.team1.portal.domain.task.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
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
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

    // 조직 리더의 확인을 실제 역할·시각·정규화 메모와 저장하고 잠금 순서 보존
    @Test
    void reviewsDoneTaskAndPreservesActualActor() {
        service.review(user(role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1", null)), "20", request);
        assertEquals("REVIEWED", task.getStatus());
        var saved = ArgumentCaptor.forClass(TaskAction.class);
        verify(actions).saveAndFlush(saved.capture());
        var action = saved.getValue();
        assertEquals("REVIEW", action.getAction());
        assertEquals(3L, action.getActorId());
        assertEquals(UserRoleType.LEADER, action.getActorRole());
        assertEquals(now, action.getCreatedAt());
        assertEquals("확인", action.getMemo());
        assertNull(action.getTaskSnapshot());
        assertTrue(action.matchesReview(20L, 3L, request));
        var order = inOrder(courses, tasks, actions);
        order.verify(courses).findLockedById(10L);
        order.verify(tasks).findLockedById(20L);
        order.verify(actions).findByRequestId(request.requestId());
        order.verify(tasks).flush();
        order.verify(actions).saveAndFlush(any());
    }

    // 담당자·열람 전용·조회만 가능한 다른 영역 리더는 확인할 수 없음
    @Test
    void rejectsReadOnlyAndOutOfScopeRoles() {
        for (var role : List.of(
                role(UserRoleType.ASSIGNEE, null, "1", null),
                role(UserRoleType.VIEWER, null, "1", null),
                role(UserRoleType.LEADER, LeaderType.ORG_UNIT, "9", null),
                role(UserRoleType.LEADER, LeaderType.AREA, "1", "9"))) {
            assertCode(ErrorCode.ACCESS_DENIED, user(role), request);
        }
        verify(actions, never()).saveAndFlush(any());
        assertEquals("DONE", task.getStatus());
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

    // 미완료·이미 확인·확인 불필요·오래된 버전·상시·보관·대체 업무는 변경 없음
    @Test
    void rejectsInvalidStateAndVersion() {
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        for (String status : List.of("TODO", "REVIEWED")) {
            ReflectionTestUtils.setField(task, "status", status);
            assertCode(ErrorCode.CONFLICT, admin, request);
        }
        ReflectionTestUtils.setField(task, "status", "DONE");
        assertCode(ErrorCode.CONFLICT, admin, new ReviewTaskRequest(0L, UUID.randomUUID(), null));
        ReflectionTestUtils.setField(task, "requiresReviewSnapshot", false);
        assertCode(ErrorCode.CONFLICT, admin, request);
        ReflectionTestUtils.setField(task, "requiresReviewSnapshot", true);
        ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.ALWAYS);
        assertCode(ErrorCode.CONFLICT, admin, request);
        ReflectionTestUtils.setField(task, "referenceTypeSnapshot", ReferenceType.COURSE_START);
        ReflectionTestUtils.setField(task, "superseded", true);
        assertCode(ErrorCode.CONFLICT, admin, request);
        ReflectionTestUtils.setField(task, "superseded", false);
        ReflectionTestUtils.setField(course, "deletedAt", now);
        assertCode(ErrorCode.CONFLICT, admin, request);
        assertEquals("DONE", task.getStatus());
        verify(tasks, never()).flush();
        verify(actions, never()).saveAndFlush(any());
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

    // 비로그인·비활성·승인 대기·ID 오류·없는 업무는 상태 변경 전에 거부
    @Test
    void rejectsInvalidAccountAndTaskIds() {
        assertCode(ErrorCode.UNAUTHENTICATED, null, request);
        for (var state : List.of(UserStatus.PENDING, UserStatus.INACTIVE)) {
            var user = new AuthResponse.UserInfo("3", "a@example.com", "사용자", state, null, List.of(), List.of());
            assertCode(state == UserStatus.PENDING ? ErrorCode.APPROVAL_REQUIRED : ErrorCode.ACCOUNT_INACTIVE,
                    user, request);
        }
        var admin = user(role(UserRoleType.ADMIN, null, null, null));
        for (String id : List.of("bad", "0", "9223372036854775808")) {
            assertEquals(ErrorCode.VALIDATION_ERROR,
                    assertThrows(BusinessException.class, () -> service.review(admin, id, request)).getErrorCode());
        }
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> service.review(admin, "99", request)).getErrorCode());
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

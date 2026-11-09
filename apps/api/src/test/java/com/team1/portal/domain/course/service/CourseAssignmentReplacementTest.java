package com.team1.portal.domain.course.service;

import jakarta.persistence.EntityManager;
import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.*;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CourseAssignmentReplacementTest {
    private final EntityManager entityManager = mock(EntityManager.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final CourseAssignmentService service = new CourseAssignmentService(courses, assignments, areas,
            new CourseAssignmentPolicy(new TaskReadPolicy()), users, tasks, audits, mapper,
            Clock.fixed(Instant.parse("2026-11-09T15:00:00Z"), ZoneOffset.UTC), entityManager);
    private final OrgUnit org = entity(new OrgUnit("조직", 0, true, false), 1L);
    private final Area area = entity(new Area("area1", "영역 1", 0, true, false), 1L);
    private final Area other = entity(new Area("area2", "영역 2", 1, true, false), 2L);
    private final Course course = entity(new Course(entity(new Business("사업", 0, true), 1L), org,
            new CreateCourseRequest("1", "C-1", "1", "과정", LocalDate.of(2026, 11, 1),
                    LocalDate.of(2026, 11, 30), null, List.of())), 21L);
    private final User actor = entity(new User("actor@example.com", "처리자", UserStatus.ACTIVE, org), 1L);
    private final User active = entity(new User("a@example.com", "정상 담당자", UserStatus.ACTIVE, org), 3L);
    private final User inactive = entity(new User("b@example.com", "비활성 담당자", UserStatus.INACTIVE, org), 4L);
    private final User replacement = entity(new User("c@example.com", "교체 담당자", UserStatus.ACTIVE, org), 5L);
    private final CourseAssignee kept = entity(new CourseAssignee(course, area, active), 101L);
    private final CourseAssignee removed = entity(new CourseAssignee(course, area, inactive), 102L);

    // 실제 권한·차집합 계산을 사용하고 DB 후보와 버전 증가만 대체
    @BeforeEach
    void setUp() {
        when(courses.findLockedById(21L)).thenReturn(Optional.of(course));
        when(courses.incrementAssignmentVersion(eq(21L), anyLong())).thenReturn(1);
        doAnswer(invocation -> {
            ReflectionTestUtils.setField(course, "version", course.getVersion() + 1);
            return null;
        }).when(entityManager).refresh(course);
        when(areas.findAll()).thenReturn(List.of(area, other));
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(kept, removed));
        when(users.findById(1L)).thenReturn(Optional.of(actor));
        when(users.findEligibleAssignees(anyCollection(), eq(1L), eq(1L), eq(UserStatus.ACTIVE), eq(UserRoleType.ASSIGNEE)))
                .thenAnswer(invocation -> {
                    java.util.Collection<Long> ids = invocation.getArgument(0);
                    return List.of(active, replacement).stream().filter(value -> ids.contains(value.getId())).toList();
                });
    }

    // 관리자 교체는 유지할 행을 삭제하지 않고 TODO만 건수에 포함하며 버전을 한 번 증가
    @Test
    void replacesOnlyChangedRowsAndCountsTodoTasks() {
        var currentTasks = List.of(task("TODO", area), task("DONE", area), task("TODO", other));
        when(tasks.findAllLockedByCourseId(21L)).thenReturn(currentTasks);
        var result = service.replace(user(UserRoleType.ADMIN, null), "21", request("3", "5"));
        assertEquals(1, result.course().version());
        assertEquals(1, result.assignmentChange().changedAreaCount());
        assertEquals(1, result.assignmentChange().assignmentChangedTaskCount());
        assertEquals(List.of("3", "5"), result.course().assignees().getFirst().userIds());
        verify(assignments).deleteAll(List.of(removed));
        assertEquals(101L, kept.getId());
        var order = inOrder(courses, entityManager, tasks, assignments, audits);
        order.verify(courses).findLockedById(21L);
        order.verify(courses).incrementAssignmentVersion(21L, 0L);
        order.verify(entityManager).refresh(course);
        order.verify(tasks).findAllLockedByCourseId(21L);
        order.verify(assignments).deleteAll(List.of(removed));
        order.verify(assignments).flush();
        order.verify(assignments).saveAllAndFlush(any());
        order.verify(audits).saveAndFlush(any());
        verify(tasks, never()).saveAll(any());
    }

    // 다른 담당자를 추가하더라도 기존 비활성 배정을 유지하는 요청은 신규 비활성 추가로 오판하지 않음
    @Test
    void keepsExistingInactiveAssignmentDuringAnotherChange() {
        var result = service.replace(user(UserRoleType.ADMIN, null), "21", request("3", "4", "5"));
        assertEquals(List.of("3", "4", "5"), result.course().assignees().getFirst().userIds());
        assertEquals(UserStatus.INACTIVE, result.course().assignees().getFirst().users().get(1).status());
        verify(assignments, never()).deleteAll(any());
    }

    // 순서만 바뀐 전체 배정은 비활성 담당자를 그대로 유지하고 저장·후보조회·버전 증가를 생략
    @Test
    void identicalSetKeepsVersionAndInactiveAssignment() {
        var result = service.replace(user(UserRoleType.ADMIN, null), "21", request("4", "3"));
        assertEquals(0, result.course().version());
        assertEquals(0, result.assignmentChange().changedAreaCount());
        verifyNoInteractions(users, tasks, audits);
        verify(courses, never()).incrementAssignmentVersion(any(), anyLong());
        verify(assignments, never()).deleteAll(any());
        verify(assignments, never()).saveAllAndFlush(any());
    }

    // 리더는 자기 처리 범위 비활성 담당자를 교체하고 정상 공동 담당자는 유지
    @Test
    void leaderReplacesInactiveOnlyAndRecordsLeaderRole() {
        var result = service.replace(user(UserRoleType.LEADER, LeaderType.ORG_UNIT), "21", request("3", "5"));
        assertEquals(List.of("3", "5"), result.course().assignees().getFirst().userIds());
        assertFalse(result.permissions().canReplaceAssignments());
        var captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(captured.capture());
        assertEquals("LEADER", mapper.readTree(captured.getValue().getAfterData()).get("actorRole").asString());
    }

    // 정상 담당자 삭제·비활성 삭제 없는 추가·권한 밖 영역 생략은 어떤 행도 저장하기 전에 거부
    @Test
    void rejectsLeaderChangingActiveOrOutOfScopeAssignments() {
        var leader = user(UserRoleType.LEADER, LeaderType.AREA);
        assertCode(ErrorCode.ACCESS_DENIED, () -> service.replace(leader, "21", request("5")));
        assertCode(ErrorCode.ACCESS_DENIED, () -> service.replace(leader, "21", request("3", "4", "5")));
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L)))
                .thenReturn(List.of(kept, new CourseAssignee(course, other, inactive)));
        assertCode(ErrorCode.ACCESS_DENIED, () -> service.replace(leader, "21", request("3")));
        verify(courses, never()).incrementAssignmentVersion(any(), anyLong());
        verifyNoInteractions(tasks, audits);
    }

    // 리더가 전부 해제해 정상 후보가 안 남거나 신규 후보가 부적격이면 400
    @Test
    void requiresEligibleCandidateAndNormalUserAfterLeaderReplacement() {
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(21L))).thenReturn(List.of(removed));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.replace(user(UserRoleType.LEADER, LeaderType.ORG_UNIT), "21",
                new ReplaceCourseAssigneesRequest(0L, List.of())));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.replace(user(UserRoleType.ADMIN, null), "21", request("99")));
        verify(courses, never()).incrementAssignmentVersion(any(), anyLong());
        verify(assignments, never()).deleteAll(any());
    }

    // 조건부 버전 갱신에 실패하면 자식 배정·감사를 저장하거나 엔티티를 새로 읽지 않음
    @Test
    void rejectsFailedConditionalVersionIncrementBeforeAssignmentWrites() {
        when(courses.incrementAssignmentVersion(21L, 0L)).thenReturn(0);
        assertThrows(BusinessException.class,
                () -> service.replace(user(UserRoleType.ADMIN, null), "21", request("3", "5")));
        verify(entityManager, never()).refresh(any());
        verify(assignments, never()).deleteAll(any());
        verify(assignments, never()).saveAllAndFlush(any());
        verifyNoInteractions(audits);
    }

    // 관리자의 빈 전체 목록은 모든 배정 해제로 처리
    @Test
    void adminCanClearAllAssignments() {
        var result = service.replace(user(UserRoleType.ADMIN, null), "21", new ReplaceCourseAssigneesRequest(0L, List.of()));
        assertTrue(result.course().assignees().isEmpty());
        verify(assignments).deleteAll(List.of(kept, removed));
    }

    // 동일 영역·사용자 중복과 없는 영역은 첫 배정을 임의 채택하지 않고 400
    @Test
    void rejectsDuplicateAndUnknownAssignments() {
        var admin = user(UserRoleType.ADMIN, null);
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.replace(admin, "21", request("3", "3")));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.replace(admin, "21", new ReplaceCourseAssigneesRequest(0L,
                List.of(new CourseAssignees("1", List.of()), new CourseAssignees("1", List.of())))));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.replace(admin, "21", new ReplaceCourseAssigneesRequest(0L,
                List.of(new CourseAssignees("99", List.of())))));
        verify(courses, never()).incrementAssignmentVersion(any(), anyLong());
    }

    // KST 종료일 경과와 오래된 버전은 동일 배정 요청이어도 일반 교체에서 거부
    @Test
    void checksStoredEndDateAndVersionBeforeNoOp() {
        var admin = user(UserRoleType.ADMIN, null);
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2026, 11, 9));
        assertCode(ErrorCode.CONFLICT, () -> service.replace(admin, "21", request("3", "4")));
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2026, 11, 30));
        assertCode(ErrorCode.CONFLICT, () -> service.replace(admin, "21", new ReplaceCourseAssigneesRequest(1L,
                List.of(new CourseAssignees("1", List.of("3", "4"))))));
        verify(courses, never()).incrementAssignmentVersion(any(), anyLong());
    }

    // 종료 예외는 관리자·실제 변경·필수 사유를 사용하며 일반 리더나 미종료 과정에는 적용하지 않음
    @Test
    void appliesEndedAdminExceptionWithReason() {
        var admin = user(UserRoleType.ADMIN, null);
        var request = new ReplaceEndedCourseAssigneesRequest(0L, List.of(new CourseAssignees("1", List.of("3", "5"))), "  인계  ");
        assertCode(ErrorCode.CONFLICT, () -> service.replaceEnded(admin, "21", request));
        assertCode(ErrorCode.ACCESS_DENIED, () -> service.replaceEnded(user(UserRoleType.LEADER, LeaderType.ORG_UNIT), "21", request));
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2026, 11, 9));
        assertCode(ErrorCode.CONFLICT, () -> service.replaceEnded(admin, "21", new ReplaceEndedCourseAssigneesRequest(0L,
                List.of(new CourseAssignees("1", List.of("3", "4"))), "사유")));
        var result = service.replaceEnded(admin, "21", request);
        assertTrue(result.course().isReadOnly());
        var captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(captured.capture());
        assertEquals("COURSE_ENDED_ASSIGNMENTS_UPDATE", captured.getValue().getAction());
        assertEquals("인계", mapper.readTree(captured.getValue().getAfterData()).get("reason").asString());
    }

    // 감사 저장 실패는 성공 응답으로 바꾸지 않고 상위 트랜잭션에 전파
    @Test
    void propagatesAuditFailure() {
        when(audits.saveAndFlush(any())).thenThrow(new IllegalStateException("감사 저장 실패"));
        assertThrows(IllegalStateException.class,
                () -> service.replace(user(UserRoleType.ADMIN, null), "21", request("3", "5")));
    }

    // 비교할 영역 1의 전체 공동 담당 목록 준비
    private ReplaceCourseAssigneesRequest request(String... ids) {
        return new ReplaceCourseAssigneesRequest(0L, List.of(new CourseAssignees("1", List.of(ids))));
    }

    // 같은 조직의 관리자·조직/영역 리더 준비
    private AuthResponse.UserInfo user(UserRoleType role, LeaderType type) {
        var orgInfo = new AuthResponse.OrgUnitInfo("1", "조직");
        return new AuthResponse.UserInfo("1", "actor@example.com", "처리자", UserStatus.ACTIVE, orgInfo, List.of(),
                List.of(new AuthResponse.RoleInfo(role, role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                        type, null, role == UserRoleType.ADMIN ? null : orgInfo,
                        type == LeaderType.AREA ? new AuthResponse.AreaInfo("1", "영역 1") : null)));
    }

    // 건수 검증에 필요한 상태·영역을 가진 업무 준비
    private Task task(String status, Area area) {
        var task = mock(Task.class);
        when(task.getStatus()).thenReturn(status);
        when(task.getArea()).thenReturn(area);
        return task;
    }

    // 공통 오류 코드 검증
    private void assertCode(ErrorCode code, Runnable action) {
        assertEquals(code, assertThrows(BusinessException.class, action::run).getErrorCode());
    }

    // DB 없이 저장된 ID 준비
    private static <T> T entity(T value, long id) {
        ReflectionTestUtils.setField(value, "id", id);
        return value;
    }
}

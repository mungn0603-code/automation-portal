package com.team1.portal.domain.course.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CorrectCourseEndDateRequest;
import com.team1.portal.domain.course.dto.UpdateCourseScheduleRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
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

class CourseScheduleServiceTest {
    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final TaskRecalculationService recalculation = mock(TaskRecalculationService.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Instant now = Instant.parse("2026-11-09T15:00:00Z");
    private final CourseScheduleService service = new CourseScheduleService(courses, assignments, users, audits,
            recalculation, mapper, Clock.fixed(now, ZoneOffset.UTC));
    private final OrgUnit org = entity(new OrgUnit("조직", 0, true, false), 1L);
    private final Business business = entity(new Business("사업", 0, true), 1L);
    private final Course course = entity(new Course(business, org, new CreateCourseRequest("1", "C-1", "1", "과정",
            LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), null, List.of())), 21L);
    private final User actor = entity(new User("admin@example.com", "현재 이름", UserStatus.ACTIVE, org), 1L);
    private final AuthResponse.UserInfo admin = user(UserRoleType.ADMIN, null, "1");
    private final TaskRecalculationService.Result counts = new TaskRecalculationService.Result(2, 1, 1, 0, 1, 1);

    // 파일·권한·감사 직렬화는 실제 로직을 사용하고 DB·재계산만 대체
    @BeforeEach
    void setUp() {
        when(courses.findById(21L)).thenReturn(Optional.of(course));
        when(courses.findLockedById(21L)).thenReturn(Optional.of(course));
        when(users.findById(1L)).thenReturn(Optional.of(actor));
        when(recalculation.recalculateSchedule(21L)).thenReturn(counts);
        when(audits.saveAndFlush(any())).thenAnswer(invocation -> {
            AuditLog log = invocation.getArgument(0);
            ReflectionTestUtils.setField(log, "id", 101L);
            return log;
        });
        doAnswer(invocation -> {
            ReflectionTestUtils.setField(course, "version", course.getVersion() + 1);
            return null;
        }).when(courses).flush();
    }

    // 현재 배정 담당자·같은 조직 리더·관리자만 허용하며 영역 리더·열람 전용은 거부
    @Test
    void checksScheduleRolesAndCurrentAssignment() {
        assertTrue(service.context(admin, "21").permissions().canEditSchedule());
        var leader = user(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1");
        assertTrue(service.context(leader, "21").permissions().canEditSchedule());
        var assignee = user(UserRoleType.ASSIGNEE, null, "1");
        assertThrows(BusinessException.class, () -> service.context(assignee, "21"));
        when(assignments.existsByCourse_IdAndUser_Id(21L, 1L)).thenReturn(true);
        assertTrue(service.context(assignee, "21").permissions().canEditSchedule());
        for (var denied : List.of(user(UserRoleType.LEADER, LeaderType.AREA, "1"),
                user(UserRoleType.VIEWER, null, "1"), user(UserRoleType.LEADER, LeaderType.ORG_UNIT, "2"),
                user(UserRoleType.ASSIGNEE, null, "2"))) {
            assertEquals(ErrorCode.ACCESS_DENIED,
                    assertThrows(BusinessException.class, () -> service.context(denied, "21")).getErrorCode());
        }
    }

    // 폐쇄 조직은 담당자에게 공개하지 않고 조직 리더도 지정된 조직만 허용
    @Test
    void restrictsClosedOrganizationToAdminAndItsOrgLeader() {
        ReflectionTestUtils.setField(org, "closed", true);
        when(assignments.existsByCourse_IdAndUser_Id(21L, 1L)).thenReturn(true);
        assertThrows(BusinessException.class, () -> service.context(user(UserRoleType.ASSIGNEE, null, "1"), "21"));
        assertTrue(service.context(user(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1"), "21")
                .permissions().canEditSchedule());
        assertThrows(BusinessException.class,
                () -> service.context(user(UserRoleType.LEADER, LeaderType.ORG_UNIT, "2"), "21"));
    }

    // 일반 변경은 생략한 시작일을 유지하고 실제 역할·전후 날짜·재계산 결과를 감사에 보존
    @Test
    void updatesScheduleAndRecordsActualActorAndResult() {
        var result = service.update(admin, "21", request(null, "2026-12-31", 0L));
        assertEquals(LocalDate.of(2026, 11, 1), result.course().startDate());
        assertEquals(LocalDate.of(2026, 12, 31), result.course().endDate());
        assertEquals(1, result.course().version());
        assertEquals(2, course.getScheduleRevision());
        assertEquals(counts, result.recalculation());
        var captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(captured.capture());
        var log = captured.getValue();
        assertEquals("SCHEDULE_UPDATE", log.getAction());
        assertEquals("COURSE", log.getTargetType());
        assertSame(actor, log.getActor());
        assertEquals("2026-11-30", mapper.readTree(log.getBeforeData()).get("endDate").asString());
        assertEquals("ADMIN", mapper.readTree(log.getAfterData()).get("actorRole").asString());
        assertEquals(1, mapper.readTree(log.getAfterData()).get("recalculation").get("deadlineChangedTaskCount").asInt());
        var order = inOrder(courses, recalculation, audits);
        order.verify(courses).findLockedById(21L);
        order.verify(recalculation).recalculateSchedule(21L);
        order.verify(audits).saveAndFlush(any());
        order.verify(courses).flush();
    }

    // 복수 역할은 관리자→대상 조직 리더→현재 배정 담당자 순으로 처리 역할 기록
    @Test
    void recordsRolePriorityAcrossCombinedRoles() {
        var assignee = user(UserRoleType.ASSIGNEE, null, "1").roles().getFirst();
        var leader = user(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1").roles().getFirst();
        var areaLeader = user(UserRoleType.LEADER, LeaderType.AREA, "1").roles().getFirst();
        var profiles = List.of(List.of(areaLeader, assignee), List.of(assignee, leader),
                List.of(leader, admin.roles().getFirst(), assignee));
        when(assignments.existsByCourse_IdAndUser_Id(21L, 1L)).thenReturn(true);
        for (int index = 0; index < profiles.size(); index++) {
            var combined = new AuthResponse.UserInfo("1", "a@example.com", "사용자", UserStatus.ACTIVE,
                    new AuthResponse.OrgUnitInfo("1", "조직"), List.of(), profiles.get(index));
            service.update(combined, "21", request(null, LocalDate.of(2026, 12, 1).plusDays(index).toString(), index));
        }
        var captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits, times(3)).saveAndFlush(captured.capture());
        assertEquals(List.of("ASSIGNEE", "LEADER", "ADMIN"), captured.getAllValues().stream()
                .map(log -> mapper.readTree(log.getAfterData()).get("actorRole").asString()).toList());
    }

    // 동일 값은 권한·버전을 확인한 후 건수 0을 반환하며 재계산·이력·버전을 늘리지 않음
    @Test
    void noOpKeepsVersionAndHistoryButStillChecksCurrentVersion() {
        var result = service.update(admin, "21", request(null, "2026-11-30", 0L));
        assertEquals(0, result.course().version());
        assertEquals(1, course.getScheduleRevision());
        assertEquals(new TaskRecalculationService.Result(0, 0, 0, 0, 0, 0), result.recalculation());
        assertThrows(BusinessException.class, () -> service.update(admin, "21", request(null, "2026-11-30", 1L)));
        verifyNoInteractions(recalculation, audits, users);
        verify(courses, never()).flush();
    }

    // KST로 이미 종료됐으면 요청 종료일을 미래로 보내거나 동일 값이어도 일반 수정 거부
    @Test
    void checksStoredEndDateUsingKoreanTodayBeforeApplyingRequest() {
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2026, 11, 9));
        assertTrue(service.context(admin, "21").permissions().canCorrectEndDate());
        for (String end : List.of("2026-12-31", "2026-11-09")) {
            assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                    () -> service.update(admin, "21", request(null, end, 0L))).getErrorCode());
        }
        verifyNoInteractions(recalculation, audits);
    }

    // 종료일 당일까지는 일반 변경을 허용하고 새 종료일이 과거면 저장 후 권한도 다시 계산
    @Test
    void allowsEditingOnEndDateAndReturnsPermissionsForNewEndDate() {
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2026, 11, 10));
        var result = service.update(admin, "21", request(null, "2026-11-09", 0L));
        assertTrue(result.course().isReadOnly());
        assertFalse(result.permissions().canEditSchedule());
        assertTrue(result.permissions().canCorrectEndDate());
    }

    // 관리자 정정은 기존 시작일을 유지하고 공백을 정리한 필수 사유와 당시 역할 기록
    @Test
    void correctsEndedCourseAndPreservesReason() {
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2026, 11, 9));
        var result = service.correctEndDate(admin, "21", new CorrectCourseEndDateRequest(0L, "2026-12-31", "  오입력 정정  "));
        assertEquals(LocalDate.of(2026, 11, 1), result.course().startDate());
        assertTrue(result.permissions().canEditSchedule());
        assertFalse(result.permissions().canCorrectEndDate());
        var captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(captured.capture());
        assertEquals("END_DATE_CORRECTION", captured.getValue().getAction());
        assertEquals("오입력 정정", mapper.readTree(captured.getValue().getAfterData()).get("reason").asString());
    }

    // 일반 리더 정정·미종료·같은 종료일·오래된 버전은 변경 없이 거부
    @Test
    void refusesInvalidCorrectionStatesAndRoles() {
        var request = new CorrectCourseEndDateRequest(0L, "2026-12-31", "사유");
        assertThrows(BusinessException.class,
                () -> service.correctEndDate(user(UserRoleType.LEADER, LeaderType.ORG_UNIT, "1"), "21", request));
        assertThrows(BusinessException.class, () -> service.correctEndDate(admin, "21", request));
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2026, 11, 9));
        assertThrows(BusinessException.class,
                () -> service.correctEndDate(admin, "21", new CorrectCourseEndDateRequest(0L, "2026-11-09", "사유")));
        assertThrows(BusinessException.class,
                () -> service.correctEndDate(admin, "21", new CorrectCourseEndDateRequest(1L, "2026-12-31", "사유")));
        verifyNoInteractions(recalculation, audits);
    }

    // 실제 날짜·순서·최소 지정 필드를 검사하고 잘못된 입력은 상태를 바꾸지 않음
    @Test
    void rejectsInvalidDateAndMissingChanges() {
        for (String date : List.of("2026-02-30", "2026-1-01", "0000-01-01")) {
            assertThrows(BusinessException.class, () -> service.update(admin, "21", request(null, date, 0L)));
        }
        assertThrows(BusinessException.class, () -> service.update(admin, "21", request(null, "2026-10-31", 0L)));
        assertThrows(BusinessException.class, () -> service.update(admin, "21", request(null, null, 0L)));
        assertEquals(1, course.getScheduleRevision());
        verifyNoInteractions(recalculation, audits);
    }

    // 이력은 저장된 날짜·당시 역할을 쓰되 처리자 이름은 현재 값을 반환
    @Test
    void returnsStoredDatesAndHistoricalRoleWithCurrentActorName() {
        service.update(admin, "21", request(null, "2026-12-31", 0L));
        var captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(captured.capture());
        when(audits.findAllByTargetTypeAndTargetIdAndActionIn(eq("COURSE"), eq(21L), anyCollection(), any()))
                .thenReturn(new PageImpl<>(List.of(captured.getValue())));
        actor.applySeedData("새 이름", UserStatus.ACTIVE, org);
        var result = service.changes(admin, "21", 0, 20);
        assertEquals("새 이름", result.items().getFirst().actor().name());
        assertEquals(UserRoleType.ADMIN, result.items().getFirst().actor().role());
        assertEquals(LocalDate.of(2026, 11, 30), result.items().getFirst().before().endDate());
        assertEquals(LocalDate.of(2026, 12, 31), result.items().getFirst().after().endDate());
    }

    // 재계산 실패는 상위 트랜잭션에 전파하며 감사 이력을 남기지 않음
    @Test
    void propagatesRecalculationFailureBeforeAuditing() {
        when(recalculation.recalculateSchedule(21L)).thenThrow(new IllegalStateException("재계산 실패"));
        assertThrows(IllegalStateException.class, () -> service.update(admin, "21", request(null, "2026-12-31", 0L)));
        verifyNoInteractions(audits);
    }

    // 감사 저장 실패도 전체 변경의 롤백 원인으로 전파
    @Test
    void propagatesAuditFailure() {
        when(audits.saveAndFlush(any())).thenThrow(new IllegalStateException("감사 저장 실패"));
        assertThrows(IllegalStateException.class, () -> service.update(admin, "21", request(null, "2026-12-31", 0L)));
    }

    // 보관·계정 상태·잘못된 ID와 페이지는 공통 오류로 처리
    @Test
    void rejectsArchivedInactiveAndInvalidLookupRequests() {
        assertThrows(BusinessException.class, () -> service.context(null, "21"));
        for (var status : List.of(UserStatus.INACTIVE, UserStatus.PENDING)) {
            var denied = new AuthResponse.UserInfo("1", "a@example.com", "사용자", status, null, List.of(), admin.roles());
            assertThrows(BusinessException.class, () -> service.context(denied, "21"));
        }
        for (String id : List.of("0", "bad", "9223372036854775808")) {
            assertThrows(BusinessException.class, () -> service.context(admin, id));
        }
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> service.context(admin, "99")).getErrorCode());
        for (int[] page : List.of(new int[]{-1, 20}, new int[]{0, 0}, new int[]{0, 101}, new int[]{Integer.MAX_VALUE, 100})) {
            assertThrows(BusinessException.class, () -> service.changes(admin, "21", page[0], page[1]));
        }
        ReflectionTestUtils.setField(course, "deletedAt", now);
        assertThrows(BusinessException.class, () -> service.context(admin, "21"));
        assertThrows(BusinessException.class, () -> service.update(admin, "21", request(null, "2026-12-31", 0L)));
    }

    // 생략 가능한 날짜를 지정한 요청 준비
    private UpdateCourseScheduleRequest request(String start, String end, long version) {
        var request = new UpdateCourseScheduleRequest();
        request.setVersion(version);
        if (start != null) {
            request.setStartDate(start);
        }
        if (end != null) {
            request.setEndDate(end);
        }
        return request;
    }

    // 역할 범위의 조직을 바꿔 인증 응답 준비
    private AuthResponse.UserInfo user(UserRoleType role, LeaderType leaderType, String orgId) {
        var orgInfo = new AuthResponse.OrgUnitInfo(orgId, "조직");
        return new AuthResponse.UserInfo("1", "a@example.com", "사용자", UserStatus.ACTIVE, orgInfo, List.of(),
                List.of(new AuthResponse.RoleInfo(role, role == UserRoleType.ADMIN ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                        leaderType, null, role == UserRoleType.ADMIN ? null : orgInfo)));
    }

    // DB 없이 시험 대상 ID 준비
    private static <T> T entity(T value, long id) {
        ReflectionTestUtils.setField(value, "id", id);
        return value;
    }
}

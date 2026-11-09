package com.team1.portal.domain.course.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.dto.UpdateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.task.service.TaskGenerationService;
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

class CourseDetailsServiceTest {
    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final TaskGenerationService generation = mock(TaskGenerationService.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final CourseService service = new CourseService(courses, assignments, mock(BusinessRepository.class),
            mock(OrgUnitRepository.class), mock(AreaRepository.class), users, generation, audits, mapper,
            Clock.fixed(Instant.parse("2027-03-31T15:00:00Z"), ZoneOffset.UTC));
    private final Business business = entity(new Business("사업", 0, true), 1L);
    private final OrgUnit org = entity(new OrgUnit("조직", 0, true, false), 2L);
    private final Course course = entity(new Course(business, org, new CreateCourseRequest("1", "C-1", "2", "기존 이름",
            LocalDate.of(2027, 1, 31), LocalDate.of(2027, 4, 1), 30, List.of())), 21L);
    private final User actor = entity(new User("admin@example.com", "관리자", UserStatus.ACTIVE, org), 1L);
    private final AuthResponse.UserInfo admin = user(UserStatus.ACTIVE, UserRoleType.ADMIN);

    // 현재 과정과 관리자만 준비하고 감사 JSON은 실제 직렬화 사용
    @BeforeEach
    void setUp() {
        when(courses.findLockedById(21L)).thenReturn(Optional.of(course));
        when(users.findById(1L)).thenReturn(Optional.of(actor));
        doAnswer(invocation -> {
            ReflectionTestUtils.setField(course, "version", course.getVersion() + 1);
            return null;
        }).when(courses).flush();
    }

    // 종료일 당일 이름만 수정해도 정원·일정·개정을 유지하고 실제 전후 값과 역할을 기록
    @Test
    void changesNameWithoutTouchingCapacityOrSchedule() {
        var request = request(0);
        request.setName("  바꾼 이름  ");
        var result = service.update(admin, "21", request).course();
        assertEquals("바꾼 이름", result.name());
        assertEquals(30, result.capacity());
        assertEquals(1, result.version());
        assertEquals(1, result.scheduleRevision());
        assertEquals(LocalDate.of(2027, 1, 31), result.startDate());
        assertEquals(LocalDate.of(2027, 4, 1), result.endDate());
        var captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(captured.capture());
        assertEquals("COURSE_UPDATE", captured.getValue().getAction());
        assertEquals("기존 이름", mapper.readTree(captured.getValue().getBeforeData()).get("name").asString());
        assertEquals("ADMIN", mapper.readTree(captured.getValue().getAfterData()).get("actorRole").asString());
        var order = inOrder(courses, audits);
        order.verify(courses).findLockedById(21L);
        order.verify(audits).saveAndFlush(any());
        order.verify(courses).flush();
        verifyNoInteractions(generation);
    }

    // 명시적 정원 null은 제거이며 생략한 이름은 유지
    @Test
    void clearsExplicitNullCapacityAndPreservesOmittedName() {
        var request = request(0);
        request.setCapacity(null);
        var result = service.update(admin, "21", request).course();
        assertNull(result.capacity());
        assertEquals("기존 이름", result.name());
        var captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(captured.capture());
        assertEquals(30, mapper.readTree(captured.getValue().getBeforeData()).get("capacity").asInt());
        assertTrue(mapper.readTree(captured.getValue().getAfterData()).get("details").get("capacity").isNull());
        verifyNoInteractions(generation);
    }

    // 동일 값은 감사·버전을 늘리지 않지만 오래된 version은 여전히 거부
    @Test
    void noOpChecksVersionWithoutWritingAudit() {
        var request = request(0);
        request.setName("기존 이름");
        assertEquals(0, service.update(admin, "21", request).course().version());
        request.setVersion(1L);
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.update(admin, "21", request)).getErrorCode());
        verifyNoInteractions(audits, users, generation);
        verify(courses, never()).flush();
    }

    // KST 종료일 경과·보관·오래된 버전은 변경 요청을 적용하기 전에 거부
    @Test
    void refusesEndedArchivedAndStaleCourses() {
        var request = request(0);
        request.setCapacity(0);
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2027, 3, 31));
        assertThrows(BusinessException.class, () -> service.update(admin, "21", request));
        ReflectionTestUtils.setField(course, "endDate", LocalDate.of(2027, 4, 1));
        ReflectionTestUtils.setField(course, "deletedAt", Instant.parse("2027-03-01T00:00:00Z"));
        assertThrows(BusinessException.class, () -> service.update(admin, "21", request));
        ReflectionTestUtils.setField(course, "deletedAt", null);
        request.setVersion(1L);
        assertThrows(BusinessException.class, () -> service.update(admin, "21", request));
        assertEquals(30, course.getCapacity());
        verifyNoInteractions(audits, users, generation);
    }

    // 리더·담당자·열람 전용과 비활성·승인 대기는 과정 조회 전에 거부
    @Test
    void requiresActiveAdminBeforeLoadingCourse() {
        for (var role : List.of(UserRoleType.LEADER, UserRoleType.ASSIGNEE, UserRoleType.VIEWER)) {
            assertThrows(BusinessException.class, () -> service.update(user(UserStatus.ACTIVE, role), "21", request(0)));
        }
        for (var status : List.of(UserStatus.INACTIVE, UserStatus.PENDING)) {
            assertThrows(BusinessException.class, () -> service.update(user(status, UserRoleType.ADMIN), "21", request(0)));
        }
        assertThrows(BusinessException.class, () -> service.update(null, "21", request(0)));
        verifyNoInteractions(courses, audits);
    }

    // 변경 필드가 없거나 대상이 없으면 필드 오류·404로 구분
    @Test
    void rejectsMissingFieldsAndMissingCourse() {
        assertEquals(ErrorCode.VALIDATION_ERROR,
                assertThrows(BusinessException.class, () -> service.update(admin, "21", request(0))).getErrorCode());
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> service.update(admin, "99", request(0))).getErrorCode());
        verifyNoInteractions(audits, generation);
    }

    // 감사 저장 실패는 삼키지 않고 과정 변경 트랜잭션의 롤백 원인으로 전파
    @Test
    void propagatesAuditFailure() {
        var request = request(0);
        request.setCapacity(0);
        when(audits.saveAndFlush(any())).thenThrow(new IllegalStateException("감사 저장 실패"));
        assertThrows(IllegalStateException.class, () -> service.update(admin, "21", request));
        verifyNoInteractions(generation);
    }

    // 엔티티도 잘못된 이름·정원은 변경 전에 거부하고 정원 0은 허용
    @Test
    void entityValidatesDetailsBeforeMutation() {
        assertThrows(IllegalArgumentException.class, () -> course.changeDetails(" ", 0));
        assertThrows(IllegalArgumentException.class, () -> course.changeDetails("정상", -1));
        assertEquals("기존 이름", course.getName());
        assertEquals(30, course.getCapacity());
        assertTrue(course.changeDetails("기존 이름", 0));
        assertEquals(1, course.getScheduleRevision());
    }

    // 변경 필드를 아직 지정하지 않은 현재 버전 요청 준비
    private UpdateCourseRequest request(long version) {
        var request = new UpdateCourseRequest();
        request.setVersion(version);
        return request;
    }

    // 상태·역할별 현재 세션 응답 준비
    private static AuthResponse.UserInfo user(UserStatus status, UserRoleType role) {
        return new AuthResponse.UserInfo("1", "admin@example.com", "사용자", status, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null)));
    }

    // DB 없이 시험 대상 ID를 부여
    private static <T> T entity(T value, long id) {
        ReflectionTestUtils.setField(value, "id", id);
        return value;
    }
}

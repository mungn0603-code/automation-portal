package com.team1.portal.domain.home;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.home.dto.AssigneeHomeQuery;
import com.team1.portal.domain.home.repository.AssigneeHomeRepository;
import com.team1.portal.domain.home.repository.AssigneeHomeRepository.TaskGroup;
import com.team1.portal.domain.home.service.AssigneeHomeService;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.Pageable;

import java.time.*;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AssigneeHomeServiceTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final AssigneeHomeRepository home = mock(AssigneeHomeRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final TaskReadService taskRead = mock(TaskReadService.class);
    private final TaskReadPolicy policy = new TaskReadPolicy();
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-12T16:00:00Z"), ZoneOffset.UTC);
    private final LocalDate today = LocalDate.of(2026, 11, 13);
    private final AssigneeHomeService service = new AssigneeHomeService(
            businesses, assignments, holidays, home, tasks, taskRead, policy, clock, 2
    );

    // 페이지가 비어 있어도 집계 결과를 비교할 수 있도록 업무 목록 조회만 대체한다.
    @BeforeEach
    void setUp() {
        when(businesses.findById(1L)).thenReturn(Optional.of(new Business("사업", 0, true)));
        when(holidays.findHolidayDates()).thenReturn(Set.of(LocalDate.of(2026, 11, 16)));
        when(taskRead.page(any(), any(), any())).thenAnswer(invocation -> {
            Pageable page = invocation.getArgument(2);
            return new TaskResponse.TaskPage(List.of(), page.getPageNumber(), page.getPageSize(), 0, 0);
        });
    }

    // KST 자정·주말·월요일 휴일을 적용하고 과정 필터·빈 페이지가 전체 집계를 줄이지 않는다.
    @Test
    void keepsWholeSummaryAcrossCourseFiltersAndPages() {
        assignedCourse(10L, "가 과정");
        when(home.aggregate(any())).thenReturn(List.of(
                group(10, today.minusDays(1), "TODO", 2), group(10, today, "TODO", 3),
                group(10, today.plusDays(4), "TODO", 5), group(10, today.plusDays(5), "TODO", 7),
                group(10, today.plusDays(6), "TODO", 11), group(10, today, "DONE", 13),
                group(10, null, "TODO", 17)
        ));
        var result = service.get(user(), query("mine", "999", 4, 1));

        assertEquals(today, result.today());
        assertEquals(2, result.dueSoonBusinessDays());
        assertEquals(3, result.summary().todayCount());
        assertEquals(2, result.summary().overdueCount());
        assertEquals(15, result.summary().dueSoonCount());
        assertEquals(3, result.dayTasks().mineCount());
        assertEquals(0, result.dayTasks().otherCount());
        assertEquals(5, result.calendar().size());
        assertEquals(2, result.calendar().getFirst().overdueCount());
        assertEquals(0, result.courses().totalElements());
        assertTrue(result.courses().items().isEmpty());
        verify(assignments).findHomeAssignments(7L, 1L);
        verify(home).aggregate(any());
    }

    // all은 달력·진행률만 넓히고 내 알림 요약은 동일하게 유지한다.
    @Test
    void separatesOwnSummaryFromVisibleCalendarAndCourseProgress() {
        assignedCourse(10L, "가 과정");
        var own = List.of(group(10, today, "TODO", 2), group(10, today, "REVIEWED", 1));
        var all = List.of(group(10, today, "TODO", 6), group(10, today, "REVIEWED", 3));
        when(home.aggregate(any()))
                .thenReturn(own)
                .thenReturn(all);
        var result = service.get(user(), query("all", null, 9, 1));

        assertEquals(2, result.summary().todayCount());
        assertEquals(2, result.dayTasks().mineCount());
        assertEquals(4, result.dayTasks().otherCount());
        assertEquals(6, result.calendar().getFirst().incompleteCount());
        assertEquals(1, result.courses().totalElements());
        assertEquals(1, result.courses().totalPages());
        assertTrue(result.courses().items().isEmpty());
    }

    // 업무 없는 배정 과정도 남기고 다음 업무가 없으면 ID로 안정 정렬한다.
    @Test
    void includesAssignedCoursesWithoutTasksAndPagesThem() {
        var second = assignedCourse(20L, "가 과정");
        var first = course(10L, "나 과정");
        var area = mock(Area.class);
        when(area.getId()).thenReturn(2L);
        var links = List.of(link(first, area), link(second, area));
        when(assignments.findHomeAssignments(7L, 1L)).thenReturn(links);
        when(home.aggregate(any())).thenReturn(List.of());
        when(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(10L)))
                .thenReturn(List.of());

        var result = service.get(user(), query("mine", null, 0, 1));
        assertEquals(2, result.courses().totalElements());
        assertEquals(2, result.courses().totalPages());
        var item = result.courses().items().getFirst();
        assertEquals("10", item.course().id());
        assertTrue(item.course().isReadOnly());
        assertEquals(0, item.totalCount());
        assertEquals(0, item.completedCount());
        assertNull(item.nextTask());
        verifyNoInteractions(tasks);
    }

    // 비활성 사업은 없는 사업과 동일하게 거부하며 집계를 조회하지 않는다.
    @Test
    void rejectsInactiveBusinessBeforeReadingAssignments() {
        when(businesses.findById(1L)).thenReturn(Optional.of(new Business("비활성", 0, false)));
        assertThrows(BusinessException.class, () -> service.get(user(), query("mine", null, 0, 20)));
        verifyNoInteractions(assignments, home, tasks);
    }

    // 승인 대기·비활성 사용자는 저장소 조회 전에 공통 계정 검사로 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "INACTIVE"})
    void rejectsUnavailableAccounts(String status) {
        var active = user();
        var user = new AuthResponse.UserInfo(active.id(), active.email(), active.name(), UserStatus.valueOf(status),
                active.orgUnit(), active.areas(), active.roles());
        assertThrows(BusinessException.class, () -> service.get(user, query("mine", null, 0, 20)));
        verifyNoInteractions(businesses, assignments, home);
    }

    // 조회 대상이 없으면 빈 페이지·달력·0건을 반환한다.
    @Test
    void returnsEmptyHomeWithoutAssignments() {
        when(assignments.findHomeAssignments(7L, 1L)).thenReturn(List.of());
        var result = service.get(user(), query("mine", null, 0, 20));
        assertEquals(0, result.summary().todayCount());
        assertEquals(0, result.courses().totalElements());
        assertTrue(result.calendar().isEmpty());
        verifyNoInteractions(home, tasks, taskRead);
    }

    // 같은 조직의 자신의 배정 영역을 구성한다.
    private Course assignedCourse(long id, String name) {
        var course = course(id, name);
        var area = mock(Area.class);
        when(area.getId()).thenReturn(2L);
        when(assignments.findHomeAssignments(7L, 1L)).thenReturn(List.of(link(course, area)));
        return course;
    }

    // 날짜 경과 과정을 집계에서 제외하지 않는지 확인할 최소 엔티티를 만든다.
    private Course course(long id, String name) {
        var course = mock(Course.class);
        var org = mock(OrgUnit.class);
        var business = mock(Business.class);
        when(course.getId()).thenReturn(id);
        when(course.getName()).thenReturn(name);
        when(course.getBusiness()).thenReturn(business);
        when(business.getId()).thenReturn(1L);
        when(course.getOrgUnit()).thenReturn(org);
        when(org.getId()).thenReturn(3L);
        when(course.getEndDate()).thenReturn(today.minusDays(1));
        return course;
    }

    // 현재 사용자 배정은 서비스의 실제 조회 정책을 통과하도록 만든다.
    private CourseAssignee link(Course course, Area area) {
        return new CourseAssignee(course, area, mock(User.class));
    }

    // 현재 역할·영역 정보를 가진 담당자를 만든다.
    private AuthResponse.UserInfo user() {
        var org = new AuthResponse.OrgUnitInfo("3", "조직");
        return new AuthResponse.UserInfo("7", "user@example.com", "담당자", UserStatus.ACTIVE, org,
                List.of(new AuthResponse.AreaInfo("2", "영역", true)),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, org)));
    }

    // 날짜 기본값과 서로 독립적인 과정·알림 페이지를 사용한다.
    private AssigneeHomeQuery query(String scope, String courseId, int page, int size) {
        return new AssigneeHomeQuery("1", scope, null, null, courseId, null, page, size, 0, 1);
    }

    // 실제 업무 대신 SQL 집계 결과를 만들어 서비스의 합산 책임만 검증한다.
    private TaskGroup group(long courseId, LocalDate date, String status, long count) {
        return new TaskGroup(courseId, date, status, count, 100L);
    }
}

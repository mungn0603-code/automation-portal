package com.team1.portal.domain.home;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.home.dto.LeaderHomeQuery;
import com.team1.portal.domain.home.repository.LeaderHomeRepository;
import com.team1.portal.domain.home.repository.LeaderHomeRepository.DeadlineGroup;
import com.team1.portal.domain.home.service.LeaderHomeService;
import com.team1.portal.domain.home.service.LeaderHomeDetailsService;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import org.springframework.data.domain.Page;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import java.time.*;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LeaderHomeServiceTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final LeaderHomeRepository home = mock(LeaderHomeRepository.class);
    private final TaskReadService reads = mock(TaskReadService.class);
    private final LocalDate today = LocalDate.of(2026, 11, 13);
    private final LeaderHomeService service = new LeaderHomeService(businesses, holidays, home, reads,
            new TaskReadPolicy(), new LeaderHomeDetailsService(home, mock(CourseAssigneeRepository.class),
                    mock(TaskRepository.class), reads, new TaskReadPolicy()),
            Clock.fixed(Instant.parse("2026-11-12T16:00:00Z"), ZoneOffset.UTC), 2
    );

    // KST·주말·휴일 경계를 반영하고 빈 페이지에서도 전체 요약과 독립 페이지를 유지한다.
    @Test
    void aggregatesAcrossEmptyPagesAndBusinessDayBoundary() {
        when(businesses.findById(1L)).thenReturn(Optional.of(new Business("사업", 0, true)));
        when(holidays.findHolidayDates()).thenReturn(Set.of(today.plusDays(3)));
        when(home.records(any(), anyInt(), anyInt())).thenReturn(Page.empty());
        when(home.aggregate(any())).thenReturn(List.of(
                new DeadlineGroup(1, "영역1", today.minusDays(1), 2),
                new DeadlineGroup(1, "영역1", today.minusDays(2), 3),
                new DeadlineGroup(2, "영역2", today.minusDays(1), 7),
                new DeadlineGroup(1, "영역1", today, 11),
                new DeadlineGroup(1, "영역1", today.plusDays(5), 13),
                new DeadlineGroup(1, "영역1", today.plusDays(6), 17),
                new DeadlineGroup(1, "영역1", null, 19)
        ));
        when(reads.page(any(), any(), any())).thenAnswer(call -> {
            Pageable page = call.getArgument(2);
            long count = page.getPageSize() == 2 ? 23 : 31;
            return new TaskResponse.TaskPage(List.of(), page.getPageNumber(), page.getPageSize(), count,
                    (int) ((count + page.getPageSize() - 1) / page.getPageSize()));
        });
        var result = service.get(user(UserRoleType.LEADER), new LeaderHomeQuery(
                "1", 99, 2, 98, 3, null, null, null, null, null, null
        ));
        assertEquals(today, result.today());
        assertEquals(12, result.summary().overdueCount());
        assertEquals(24, result.summary().dueSoonCount());
        assertEquals(31, result.summary().pendingReviewCount());
        assertEquals(List.of(5L, 7L), result.summary().overdueByArea().stream().map(value -> value.count()).toList());
        assertEquals(99, result.alerts().page());
        assertEquals(98, result.pendingReviews().page());
        assertTrue(result.pendingReviews().items().isEmpty());
    }

    // 열람 전용 역할만으로는 리더 홈을 호출할 수 없으며 사업·업무 조회도 하지 않는다.
    @Test
    void rejectsViewerBeforeReadingData() {
        var error = assertThrows(BusinessException.class,
                () -> service.get(user(UserRoleType.VIEWER), new LeaderHomeQuery(
                        "1", null, null, null, null, null, null, null, null, null, null
                )));
        assertEquals(ErrorCode.ACCESS_DENIED, error.getErrorCode());
        verifyNoInteractions(businesses, holidays, home, reads);
    }

    // 선택 사업이 비활성이면 집계 전에 404로 거부한다.
    @Test
    void rejectsInactiveBusiness() {
        when(businesses.findById(1L)).thenReturn(Optional.of(new Business("사업", 0, false)));
        var error = assertThrows(BusinessException.class,
                () -> service.get(user(UserRoleType.ADMIN), new LeaderHomeQuery(
                        "1", null, null, null, null, null, null, null, null, null, null
                )));
        assertEquals(ErrorCode.NOT_FOUND, error.getErrorCode());
        verifyNoInteractions(holidays, home, reads);
    }

    // 지정 조직 리더 또는 비교할 단일 역할 사용자를 준비한다.
    private AuthResponse.UserInfo user(UserRoleType role) {
        var org = new AuthResponse.OrgUnitInfo("3", "조직");
        return new AuthResponse.UserInfo("7", "user@example.com", "리더", UserStatus.ACTIVE, org, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ORG_UNIT, LeaderType.ORG_UNIT, null, org)));
    }
}

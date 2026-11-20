package com.team1.portal.domain.home;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.home.controller.HomeController;
import com.team1.portal.domain.home.repository.AssigneeHomeRepository;
import com.team1.portal.domain.home.service.AssigneeHomeService;
import com.team1.portal.domain.home.service.LeaderHomeService;
import com.team1.portal.domain.home.service.LeaderHomeDetailsService;
import org.springframework.data.domain.Page;
import com.team1.portal.domain.home.repository.LeaderHomeRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class HomeControllerTest {
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private final LeaderHomeRepository leaderHome = mock(LeaderHomeRepository.class);
    private final TaskReadService leaderReads = mock(TaskReadService.class);
    private MockMvc mvc;

    // 실제 입력 바인딩·계정 검사·오류 응답을 통과하는 홈 API를 구성한다.
    @BeforeEach
    void setUp() {
        var service = new AssigneeHomeService(businesses, assignments, holidays,
                mock(AssigneeHomeRepository.class), mock(TaskRepository.class), mock(TaskReadService.class),
                new TaskReadPolicy(), Clock.fixed(Instant.parse("2026-11-12T16:00:00Z"), ZoneOffset.UTC), 2);
        var leader = new LeaderHomeService(businesses, holidays, leaderHome,
                leaderReads, new TaskReadPolicy(),
                new LeaderHomeDetailsService(leaderHome, assignments, mock(TaskRepository.class),
                        leaderReads, new TaskReadPolicy()), Clock.systemUTC(), 2);
        mvc = MockMvcBuilders.standaloneSetup(new HomeController(service, leader))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        var org = new AuthResponse.OrgUnitInfo("3", "조직");
        when(session.currentUser(any())).thenReturn(new AuthResponse(new AuthResponse.UserInfo(
                "7", "user@example.com", "담당자", UserStatus.ACTIVE, org, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT, null, null, org))
        )));
        when(businesses.findById(1L)).thenReturn(Optional.of(new Business("사업", 0, true)));
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        when(assignments.findHomeAssignments(7L, 1L)).thenReturn(List.of());
    }

    // 연월·선택일을 바인딩하고 빈 홈도 no-store와 KST 오늘을 반환한다.
    @Test
    void returnsEmptyHomeAndAcceptsMonth() throws Exception {
        mvc.perform(get("/api/home/assignee").param("businessId", "1")
                        .param("month", "2026-12").param("selectedDate", "2026-12-01"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.today").value("2026-11-13"))
                .andExpect(jsonPath("$.summary.todayCount").value(0))
                .andExpect(jsonPath("$.alerts.items").isEmpty())
                .andExpect(jsonPath("$.courses.totalElements").value(0));
    }

    // 잘못된 ID·범위·날짜·페이지는 업무 조회 전에 400으로 거부한다.
    @ParameterizedTest
    @CsvSource({"businessId,0", "businessId,9223372036854775808", "scope,other", "courseId,0",
            "courseSort,unknown", "month,2026-13", "selectedDate,2026-02-30", "coursePage,-1",
            "courseSize,101", "alertSize,0", "coursePage,2147483647", "alertPage,2147483647"})
    void rejectsInvalidQuery(String field, String value) throws Exception {
        var request = get("/api/home/assignee");
        if (!"businessId".equals(field)) {
            request.param("businessId", "1");
        }
        mvc.perform(request.param(field, value))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(businesses, assignments);
    }

    // 리더 API도 바인딩 오류와 페이지 초과를 업무 조회 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"businessId,0", "businessId,9223372036854775808", "alertPage,-1", "alertSize,101",
            "reviewPage,-1", "reviewSize,0", "alertPage,2147483647", "reviewPage,2147483647",
            "courseId,0", "courseId,9223372036854775808", "courseSort,unknown", "coursePage,-1", "courseSize,101",
            "recordPage,-1", "recordSize,0", "coursePage,2147483647", "recordPage,2147483647"})
    void rejectsInvalidLeaderQuery(String field, String value) throws Exception {
        var request = get("/api/home/leader");
        if (!"businessId".equals(field)) {
            request.param("businessId", "1");
        }
        mvc.perform(request.param(field, value)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(businesses, assignments);
    }

    // 담당자 단독 역할은 리더 홈의 조회 권한을 얻지 않는다.
    @Test
    void rejectsAssigneeOnLeaderHome() throws Exception {
        mvc.perform(get("/api/home/leader").param("businessId", "1"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        verifyNoInteractions(businesses, assignments);
    }


    // 관리자에게 빈 리더 홈도 기본 페이지와 no-store 응답을 제공한다.
    @Test
    void returnsEmptyLeaderHomeWithoutCaching() throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(new AuthResponse.UserInfo(
                "7", "admin@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        )));
        when(leaderHome.aggregate(any(), any())).thenReturn(List.of());
        when(leaderHome.records(any(), anyInt(), anyInt())).thenReturn(Page.empty());
        when(leaderReads.page(any(), any(), any())).thenReturn(
                new com.team1.portal.domain.task.dto.TaskResponse.TaskPage(List.of(), 0, 20, 0, 0));
        when(leaderReads.pageWithTotal(any(), any(), any(), eq(0L))).thenReturn(
                new com.team1.portal.domain.task.dto.TaskResponse.TaskPage(List.of(), 0, 20, 0, 0));
        mvc.perform(get("/api/home/leader").param("businessId", "1"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.summary.pendingReviewCount").value(0))
                .andExpect(jsonPath("$.summary.overdueByArea").isEmpty())
                .andExpect(jsonPath("$.alerts.items").isEmpty())
                .andExpect(jsonPath("$.pendingReviews.size").value(20))
                .andExpect(jsonPath("$.activeCourseCount").value(0))
                .andExpect(jsonPath("$.courses.items").isEmpty())
                .andExpect(jsonPath("$.records.items").isEmpty());
    }

}

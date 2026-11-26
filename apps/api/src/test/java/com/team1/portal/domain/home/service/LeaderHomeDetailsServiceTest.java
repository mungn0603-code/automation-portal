package com.team1.portal.domain.home.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.home.dto.LeaderHomeQuery;
import com.team1.portal.domain.home.repository.LeaderHomeRepository;
import com.team1.portal.domain.home.repository.LeaderHomeRepository.CourseDeadline;
import com.team1.portal.domain.home.repository.LeaderHomeRepository.ProgressGroup;
import com.team1.portal.domain.home.repository.LeaderHomeRepository.RecordRow;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.dto.TaskResponse;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.user.entity.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LeaderHomeDetailsServiceTest {
    private final LeaderHomeRepository home = mock(LeaderHomeRepository.class);
    private final CourseAssigneeRepository assignments = mock(CourseAssigneeRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final TaskReadService reads = mock(TaskReadService.class);
    private final LeaderHomeDetailsService service = new LeaderHomeDetailsService(
            home, assignments, tasks, reads, new TaskReadPolicy()
    );
    private final LocalDate today = LocalDate.of(2026, 11, 14);
    private final Specification<Task> visible = (root, query, cb) -> cb.conjunction();

    // 빈 과정·완료 수·영역별 확인 권한과 다음 마감의 과거 제외·동률·필터 독립성을 검증한다.
    @Test
    void buildsCourseProgressWithoutChangingWholeActiveCount() {
        var own = course(10, "나 과정", 3);
        var empty = course(20, "가 과정", 4);
        var mine = area(1, "내 영역");
        var other = area(2, "다른 영역");
        when(home.courses(1)).thenReturn(List.of(own, empty));
        when(home.areas()).thenReturn(List.of(mine, other));
        when(home.nextDeadlines(visible, today)).thenReturn(List.of(new CourseDeadline(10, today)));
        when(home.progress(visible, List.of(10L, 20L))).thenReturn(List.of(
                new ProgressGroup(10, 1, "TODO", today.minusDays(1), 2, 1),
                new ProgressGroup(10, 1, "TODO", today, 1, 8),
                new ProgressGroup(10, 2, "TODO", today, 1, 7),
                new ProgressGroup(10, 1, "TODO", today.plusDays(1), 1, 3),
                new ProgressGroup(10, 1, "DONE", today.minusDays(1), 3, 4),
                new ProgressGroup(10, 1, "REVIEWED", today, 2, 5)
        ));
        var next = mock(Task.class);
        var info = mock(TaskResponse.TaskInfo.class);
        when(info.id()).thenReturn("7");
        when(tasks.findAll(ArgumentMatchers.<Specification<Task>>any())).thenReturn(List.of(next));
        when(reads.infos(any(), eq(List.of(next)))).thenReturn(List.of(info));
        var result = service.courses(user(), query(null, "deadline"), visible, today);
        assertEquals(2, result.activeCount());
        assertEquals(2, result.page().totalElements());
        var first = result.page().items().getFirst();
        assertEquals("10", first.course().id());
        assertEquals("7", first.nextTask().id());
        assertEquals(2, first.overdueCount());
        assertEquals(5, first.areas().getFirst().completedCount());
        assertEquals(9, first.areas().getFirst().totalCount());
        assertTrue(first.areas().getFirst().canReview());
        assertFalse(first.areas().get(1).canReview());
        var last = result.page().items().getLast();
        assertNull(last.nextTask());
        assertEquals(1, last.areas().size());
        assertEquals(0, last.areas().getFirst().totalCount());
        var namePage = new LeaderHomeQuery("1", null, null, null, null, null, "name", 0, 1, null, null);
        var byName = service.courses(user(), namePage, visible, today);
        assertEquals("20", byName.page().items().getFirst().course().id());
        var filtered = service.courses(user(), query("999", "deadline"), visible, today);
        assertEquals(2, filtered.activeCount());
        assertEquals(0, filtered.page().totalElements());
        assertTrue(filtered.page().items().isEmpty());
        verify(home).nextDeadlines(visible, today);
        verify(home).progress(visible, List.of(10L, 20L));
        verify(home).progress(visible, List.of(20L));
        verify(home, times(2)).progress(eq(visible), anyList());
    }

    // 처리 기록의 메모·조직·전체 페이지 수를 보존하고 타 영역·이미 확인된 업무의 확인 버튼을 막는다.
    @Test
    void decoratesRecordsWithActualReviewPermission() {
        var own = course(10, "과정", 3);
        var other = mock(Task.class);
        when(other.getId()).thenReturn(10L);
        when(other.getCourse()).thenReturn(own);
        when(other.getArea()).thenReturn(area(2, "다른 영역"));
        when(other.getStatus()).thenReturn("DONE");
        when(other.isRequiresReviewSnapshot()).thenReturn(true);
        var reviewed = mock(Task.class);
        when(reviewed.getId()).thenReturn(20L);
        when(reviewed.getCourse()).thenReturn(own);
        when(reviewed.getArea()).thenReturn(area(1, "내 영역"));
        when(reviewed.getStatus()).thenReturn("REVIEWED");
        var first = mock(TaskResponse.TaskInfo.class);
        var second = mock(TaskResponse.TaskInfo.class);
        when(first.id()).thenReturn("10");
        when(second.id()).thenReturn("20");
        when(home.records(visible, 1, 2)).thenReturn(new PageImpl<>(
                List.of(new RecordRow(other, "완료 메모"), new RecordRow(reviewed, null)), PageRequest.of(1, 2), 9
        ));
        when(reads.infos(any(), eq(List.of(other, reviewed)))).thenReturn(List.of(first, second));
        var query = new LeaderHomeQuery("1", null, null, null, null, null, null, null, null, 1, 2);
        var result = service.records(user(), query, visible);
        assertEquals(9, result.totalElements());
        assertEquals(5, result.totalPages());
        assertEquals(1, result.page());
        assertEquals("완료 메모", result.items().getFirst().completionMemo());
        assertEquals("3", result.items().getFirst().orgUnitId());
        assertFalse(result.items().getFirst().canReview());
        assertFalse(result.items().getLast().canReview());
        when(other.getArea()).thenReturn(area(1, "내 영역"));
        assertTrue(service.records(user(), query, visible).items().getFirst().canReview());
    }

    // 과정 목록의 필터·정렬만 달리하고 나머지 페이지는 기본값으로 준비한다.
    private LeaderHomeQuery query(String courseId, String sort) {
        return new LeaderHomeQuery("1", null, null, null, null, courseId, sort, null, null, null, null);
    }

    // 자기 조직의 다른 영역은 열람만 가능한 영역 리더를 준비한다.
    private AuthResponse.UserInfo user() {
        var org = new AuthResponse.OrgUnitInfo("3", "조직");
        var area = new AuthResponse.AreaInfo("1", "내 영역", true);
        return new AuthResponse.UserInfo("7", "leader@example.com", "리더", UserStatus.ACTIVE,
                org, List.of(area), List.of(new AuthResponse.RoleInfo(
                        UserRoleType.LEADER, RoleScopeType.ALL, LeaderType.AREA, null, null, area
                )));
    }

    // 오늘이 시작일·종료일 양끝에 포함되는 과정을 준비한다.
    private Course course(long id, String name, long orgId) {
        var business = new Business("사업", 0, true);
        ReflectionTestUtils.setField(business, "id", 1L);
        var org = new OrgUnit("조직", 0, true, false);
        ReflectionTestUtils.setField(org, "id", orgId);
        var course = new Course(business, org, new CreateCourseRequest(
                "1", "C-" + id, Long.toString(orgId), name, today, today, 10, List.of()
        ));
        ReflectionTestUtils.setField(course, "id", id);
        return course;
    }

    // DB 없이도 동일한 영역 권한을 판정하도록 ID를 지정한다.
    private Area area(long id, String name) {
        var area = new Area("A-" + id, name, 0, true, true);
        ReflectionTestUtils.setField(area, "id", id);
        return area;
    }
}

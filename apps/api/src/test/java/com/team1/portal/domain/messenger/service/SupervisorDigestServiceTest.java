package com.team1.portal.domain.messenger.service;

import com.team1.portal.domain.messenger.repository.AssigneeDigestRepository;
import com.team1.portal.domain.messenger.repository.AssigneeDigestRepository.AssignedTask;
import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository;
import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository.LeaderTask;
import com.team1.portal.domain.messenger.repository.SupervisorDigestRepository.Recipient;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.AssigneeCount;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.CourseCount;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.DeadlineCounts;
import com.team1.portal.domain.messenger.service.SupervisorDigestService.LeaderEntry;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SupervisorDigestServiceTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 20);
    private final MessengerDeadlineWindow deadlines = mock(MessengerDeadlineWindow.class);
    private final AssigneeDigestRepository assignees = mock(AssigneeDigestRepository.class);
    private final SupervisorDigestRepository supervisors = mock(SupervisorDigestRepository.class);
    private final SupervisorDigestService service = new SupervisorDigestService(deadlines, assignees, supervisors);

    // 리더의 표시 항목은 10건으로 제한해도 과정별 건수에는 나머지 업무를 포함한다.
    @Test
    void limitsLeaderEntriesWithoutTruncatingCourseCounts() {
        LocalDate end = TODAY.plusDays(5);
        when(deadlines.dueSoonEnd(TODAY)).thenReturn(end);
        when(supervisors.findLeaderTasks(end)).thenReturn(LongStream.rangeClosed(1, 11)
                .mapToObj(id -> new LeaderTask(3, "리더", id, 5, "과정", "업무", TODAY))
                .toList());

        var leader = service.collect(TODAY).leaders().getFirst();

        assertThat(leader.courses()).containsExactly(new CourseCount(5, "과정", new DeadlineCounts(0, 11)));
        assertThat(leader.entries()).hasSize(10).last().extracting(LeaderEntry::taskId).isEqualTo(10L);
    }

    // 이름이 같은 담당자도 ID별로 나누고 관리자에게는 마감 건수만 제공한다.
    @Test
    void summarizesAdminDigestByAssigneeId() {
        LocalDate end = TODAY.plusDays(5);
        when(deadlines.dueSoonEnd(TODAY)).thenReturn(end);
        when(supervisors.findAdmins()).thenReturn(List.of(new Recipient(9, "관리자")));
        when(assignees.findDueThrough(end)).thenReturn(List.of(
                new AssignedTask(1, "담당자", 10, "과정", "지난 업무", TODAY.minusDays(1)),
                new AssignedTask(1, "담당자", 11, "과정", "오늘 업무", TODAY),
                new AssignedTask(2, "담당자", 11, "과정", "공동 업무", TODAY)
        ));

        var admin = service.collect(TODAY).admins().getFirst();

        assertThat(admin.assignees()).containsExactly(
                new AssigneeCount(new Recipient(1, "담당자"), new DeadlineCounts(1, 1)),
                new AssigneeCount(new Recipient(2, "담당자"), new DeadlineCounts(0, 1))
        );
    }
}

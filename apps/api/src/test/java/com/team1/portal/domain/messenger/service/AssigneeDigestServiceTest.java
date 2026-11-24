package com.team1.portal.domain.messenger.service;

import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.messenger.repository.AssigneeDigestRepository;
import com.team1.portal.domain.messenger.repository.AssigneeDigestRepository.AssignedTask;
import com.team1.portal.domain.messenger.service.AssigneeDigestService.DeadlineStage;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssigneeDigestServiceTest {
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final AssigneeDigestRepository tasks = mock(AssigneeDigestRepository.class);

    // 주말·휴일을 건너뛴 임박 경계와 7일 조회 범위를 수신자별 묶음에 반영한다.
    @Test
    void groupsByRecipientAndClassifiesEachTaskOnce() {
        LocalDate friday = LocalDate.of(2026, 11, 20);
        var service = new AssigneeDigestService(new MessengerDeadlineWindow(holidays, 2), tasks);
        when(holidays.findHolidayDates()).thenReturn(Set.of(friday.plusDays(3)));
        when(tasks.findDueThrough(friday.plusDays(7))).thenReturn(List.of(
                new AssignedTask(1, "담당자", 10, "과정 1", "지난 업무", friday.minusDays(1)),
                new AssignedTask(1, "담당자", 11, "과정 1", "오늘 마감", friday),
                new AssignedTask(1, "담당자", 12, "과정 2", "두 번째 영업일", friday.plusDays(5)),
                new AssignedTask(1, "담당자", 13, "과정 2", "세 번째 영업일", friday.plusDays(6)),
                new AssignedTask(1, "담당자", 14, "과정 2", "7일째", friday.plusDays(7)),
                new AssignedTask(2, "담당자", 10, "과정 1", "공동 배정 업무", friday.minusDays(1))
        ));

        var digests = service.collect(friday);

        assertThat(digests).extracting(AssigneeDigestService.Digest::recipientId).containsExactly(1L, 2L);
        assertThat(digests.getFirst().entries()).extracting(AssigneeDigestService.Entry::stage)
                .containsExactly(DeadlineStage.OVERDUE, DeadlineStage.DUE_SOON,
                        DeadlineStage.DUE_SOON, DeadlineStage.UPCOMING, DeadlineStage.UPCOMING);
        assertThat(digests.getLast().entries()).extracting(AssigneeDigestService.Entry::taskId).containsExactly(10L);
        verify(tasks).findDueThrough(friday.plusDays(7));
    }
}

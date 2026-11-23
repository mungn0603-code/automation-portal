package com.team1.portal.domain.calendar;

import com.team1.portal.domain.calendar.dto.HolidayResponse;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.calendar.service.HolidayDeadlineService;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class HolidayDeadlineServiceTest {
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final TemplateManagementLock lock = mock(TemplateManagementLock.class);
    private final HolidayDeadlineService service = new HolidayDeadlineService(holidays, courses, tasks, lock);

    // 휴일이 추가되면 원래 계산일에서 다시 보정해 실제 마감 변경 건수를 반환한다.
    @Test
    void movesDueDateOfAffectedTask() {
        var date = LocalDate.of(2026, 11, 20);
        when(holidays.findHolidayDates())
                .thenReturn(Set.of())
                .thenReturn(Set.of(date));
        var course = mock(Course.class);
        when(tasks.findHolidayAffectedCourseIds(date, date)).thenReturn(List.of(1L));
        when(courses.findLockedById(1L)).thenReturn(Optional.of(course));
        var task = mock(Task.class);
        when(task.getDueDate()).thenReturn(date);
        when(task.getRawDueDate()).thenReturn(date);
        when(tasks.findHolidayTargetsLocked(1L, date, date)).thenReturn(List.of(task));
        var expected = new BusinessDayCalculator().calculate(date, 0, Set.of(date));
        when(task.applyHolidayDeadline(expected)).thenReturn(true);

        assertThat(service.apply(service.beginChange())).isEqualTo(new HolidayResponse.Recalculation(1, 1));
        verify(lock).forChange();
        verify(task).applyHolidayDeadline(expected);
        assertThat(expected.dueDate()).isEqualTo(date.minusDays(1));
    }

    // 같은 날 다른 출처가 남으면 휴일 집합은 같고 업무 잠금과 재계산은 생략된다.
    @Test
    void skipsWorkWhenEffectiveHolidayDatesAreUnchanged() {
        var dates = Set.of(LocalDate.of(2026, 11, 20));
        when(holidays.findHolidayDates()).thenReturn(dates);

        assertThat(service.apply(service.beginChange())).isEqualTo(HolidayResponse.Recalculation.NONE);
        verifyNoInteractions(courses, tasks);
    }
}

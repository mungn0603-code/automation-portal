package com.team1.portal.domain.calendar.service;

import com.team1.portal.domain.calendar.dto.HolidayResponse.Recalculation;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Set;
import java.util.TreeSet;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class HolidayDeadlineService {
    private final HolidayRepository holidays;
    private final CourseRepository courses;
    private final TaskRepository tasks;
    private final TemplateManagementLock calendarLock;
    private final BusinessDayCalculator calculator = new BusinessDayCalculator();

    // 휴일 변경부터 마감 재계산까지 다른 휴일 변경과 업무 생성·일정 변경을 직렬화한다.
    public Set<LocalDate> beginChange() {
        calendarLock.forChange();
        return holidays.findHolidayDates();
    }

    // 출처를 합친 휴일 집합의 차이로 기존 업무의 영향을 계산한다.
    public Recalculation apply(Set<LocalDate> before) {
        var after = holidays.findHolidayDates();
        var changed = new TreeSet<>(before);
        for (var date : after) {
            if (!changed.add(date)) {
                changed.remove(date);
            }
        }
        if (changed.isEmpty()) {
            return Recalculation.NONE;
        }

        int updates = 0;
        int deadlineChanges = 0;
        for (Long courseId : tasks.findHolidayAffectedCourseIds(changed.first(), changed.last())) {
            var course = courses.findLockedById(courseId);
            if (course.isEmpty() || course.get().getDeletedAt() != null) {
                continue;
            }
            for (var task : tasks.findHolidayTargetsLocked(courseId, changed.first(), changed.last())) {
                var originalDueDate = task.getDueDate();
                var firstChanged = changed.ceiling(originalDueDate);
                if (firstChanged == null || firstChanged.isAfter(task.getRawDueDate())) {
                    continue;
                }
                var deadline = calculator.calculate(task.getRawDueDate(), 0, after);
                if (task.applyHolidayDeadline(deadline)) {
                    updates++;
                    if (!originalDueDate.equals(deadline.dueDate())) {
                        deadlineChanges++;
                    }
                }
            }
        }
        return new Recalculation(updates, deadlineChanges);
    }
}

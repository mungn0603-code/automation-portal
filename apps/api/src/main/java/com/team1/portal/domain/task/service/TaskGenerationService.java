package com.team1.portal.domain.task.service;

import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TaskGenerationService {
    private final TaskTemplateRepository templates;
    private final HolidayRepository holidays;
    private final TaskRepository tasks;
    private final TaskScheduleCalculator calculator = new TaskScheduleCalculator();

    // 과정 등록 트랜잭션 안에서만 생성하며 실패 시 과정·배정과 함께 롤백
    @Transactional(propagation = Propagation.MANDATORY)
    public int generate(Course course) {
        var activeTemplates = templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(
                course.getBusiness().getId()
        );
        if (activeTemplates.isEmpty()) {
            return 0;
        }
        var generated = calculator.calculate(course.getStartDate(), course.getEndDate(),
                        activeTemplates, holidays.findHolidayDates()).stream()
                .map(value -> new Task(course, value.template(), value.occurrence(),
                        value.cycle(), value.offset(), value.deadline())).toList();
        tasks.saveAllAndFlush(generated);
        return generated.size();
    }

}

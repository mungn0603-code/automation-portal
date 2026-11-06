package com.team1.portal.domain.task.service;

import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.calendar.service.MonthlyCycle;
import com.team1.portal.domain.calendar.service.MonthlyCycleCalculator;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class TaskGenerationService {
    private final TaskTemplateRepository templates;
    private final HolidayRepository holidays;
    private final TaskRepository tasks;
    private final MonthlyCycleCalculator monthlyCycles = new MonthlyCycleCalculator();
    private final BusinessDayCalculator businessDays = new BusinessDayCalculator();

    // 과정 등록 트랜잭션 안에서만 생성하며 실패 시 과정·배정과 함께 롤백
    @Transactional(propagation = Propagation.MANDATORY)
    public int generate(Course course) {
        var activeTemplates = templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(
                course.getBusiness().getId()
        );
        if (activeTemplates.isEmpty()) {
            return 0;
        }
        Set<LocalDate> holidayDates = holidays.findHolidayDates();
        var generated = new ArrayList<Task>();
        List<MonthlyCycle> cycles;
        try {
            cycles = activeTemplates.stream()
                    .anyMatch(template -> template.getReferenceType() == ReferenceType.MONTH_END)
                    ? monthlyCycles.calculate(course.getStartDate(), course.getEndDate()) : List.of();
        } catch (DateTimeException exception) {
            throw invalidDate("endDate");
        }
        for (var template : activeTemplates) {
            try {
                if (template.getReferenceType() == ReferenceType.ALWAYS) {
                    generated.add(new Task(course, template, 0, null, null, null));
                    continue;
                }
                int offset = offsetDays(template, course.getLengthType());
                if (template.getReferenceType() == ReferenceType.MONTH_END) {
                    for (int i = 0; i < cycles.size(); i++) {
                        var cycle = cycles.get(i);
                        generated.add(new Task(
                                course, template, i + 1, cycle, offset,
                                businessDays.calculate(cycle.endDate(), offset, holidayDates)
                        ));
                    }
                } else {
                    LocalDate reference = template.getReferenceType() == ReferenceType.COURSE_START
                            ? course.getStartDate() : course.getEndDate();
                    generated.add(new Task(
                            course, template, 0, null, offset,
                            businessDays.calculate(reference, offset, holidayDates)
                    ));
                }
            } catch (DateTimeException exception) {
                throw invalidDate(template.getReferenceType() == ReferenceType.COURSE_START
                        ? "startDate" : "endDate");
            }
        }
        tasks.saveAllAndFlush(generated);
        return generated.size();
    }

    // 날짜 계산에 사용한 과정 필드로 공통 입력 오류 반환
    private static BusinessException invalidDate(String field) {
        return new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, "템플릿 마감을 계산할 수 있는 과정 날짜를 입력해 주세요."))
        );
    }

    // 해당 장단기 값이 있으면 우선하고 없으면 기본 오프셋 사용
    private static int offsetDays(TaskTemplate template, LengthType lengthType) {
        Integer conditional = lengthType == LengthType.LONG
                ? template.getLongOffsetDays() : template.getShortOffsetDays();
        return conditional == null ? template.getDefaultOffsetDays() : conditional;
    }
}

package com.team1.portal.domain.task.service;

import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.calendar.service.MonthlyCycle;
import com.team1.portal.domain.calendar.service.MonthlyCycleCalculator;
import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.DateTimeException;
import java.util.List;

@Service
@RequiredArgsConstructor
public class TaskCancellationDeadlineService {
    private final HolidayRepository holidays;
    private final BusinessDayCalculator businessDays = new BusinessDayCalculator();
    private final MonthlyCycleCalculator monthlyCycles = new MonthlyCycleCalculator();

    // 완료 당시 마감 대신 현재 일정·적용 템플릿·휴일로 취소 후 마감을 계산
    public Result calculate(Task task) {
        var course = task.getCourse();
        var template = task.getTemplate();
        // 비활성은 새 과정의 생성 대상에서 제외하는 조건이며 기존 완료의 취소를 막지 않음
        // 기준 종류 변경은 단일·월 업무의 재구성이 필요하므로 기존 원본을 유지
        if (template.getReferenceType() != task.getReferenceTypeSnapshot()
                || template.getReferenceType() == ReferenceType.ALWAYS) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        Integer conditional = course.getLengthType() == LengthType.LONG
                ? template.getLongOffsetDays() : template.getShortOffsetDays();
        int offset = conditional == null ? template.getDefaultOffsetDays() : conditional;
        try {
            MonthlyCycle cycle = null;
            int occurrence = 0;
            var reference = template.getReferenceType() == ReferenceType.COURSE_START
                    ? course.getStartDate() : course.getEndDate();
            if (template.getReferenceType() == ReferenceType.MONTH_END) {
                var cycles = monthlyCycles.calculate(course.getStartDate(), course.getEndDate());
                cycle = matchingCycle(task, cycles);
                occurrence = cycles.indexOf(cycle) + 1;
                reference = cycle.endDate();
            }
            return new Result(offset, occurrence, cycle, businessDays.calculate(reference, offset, holidays.findHolidayDates()));
        } catch (DateTimeException exception) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
    }

    // 같은 실제 기간을 우선하고 없으면 유일하게 겹치는 기간에만 대응
    private static MonthlyCycle matchingCycle(Task task, List<MonthlyCycle> cycles) {
        var exact = cycles.stream().filter(cycle -> cycle.startDate().equals(task.getPeriodStart())
                && cycle.endDate().equals(task.getPeriodEnd())).findFirst();
        if (exact.isPresent()) {
            return exact.get();
        }
        if (task.getPeriodStart() == null || task.getPeriodEnd() == null) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var overlaps = cycles.stream().filter(cycle -> !cycle.startDate().isAfter(task.getPeriodEnd())
                && !cycle.endDate().isBefore(task.getPeriodStart())).toList();
        if (overlaps.size() != 1) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return overlaps.getFirst();
    }

    public record Result(
            int offset, // 현재 장단기 우선순위로 고른 달력일 오프셋
            int occurrence, // 현재 일정의 회차, 단일 업무는 0
            MonthlyCycle cycle, // 새 일정의 월 주기, 단일 업무는 null
            DeadlineResult deadline // 현재 휴일로 보정한 결과
    ) {
    }
}

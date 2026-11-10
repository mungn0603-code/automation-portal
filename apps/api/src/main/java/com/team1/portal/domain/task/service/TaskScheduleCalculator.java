package com.team1.portal.domain.task.service;

import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.calendar.service.MonthlyCycle;
import com.team1.portal.domain.calendar.service.MonthlyCycleCalculator;
import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class TaskScheduleCalculator {
    private final MonthlyCycleCalculator monthlyCycles = new MonthlyCycleCalculator();
    private final BusinessDayCalculator businessDays = new BusinessDayCalculator();

    // 신규 생성·일정 재계산이 같은 주기·오프셋·휴일 기준으로 발생분을 계산하며 저장하지 않음
    List<Occurrence> calculate(
            LocalDate startDate, // 적용할 과정 시작일
            LocalDate endDate, // 적용할 과정 종료일
            List<TaskTemplate> templates, // 적용할 활성 템플릿
            Set<LocalDate> holidays // 이번 계산에 고정한 휴일 집합
    ) {
        LengthType length = LengthType.from(startDate, endDate);
        List<MonthlyCycle> cycles;
        try {
            cycles = templates.stream().anyMatch(template -> template.getReferenceType() == ReferenceType.MONTH_END)
                    ? monthlyCycles.calculate(startDate, endDate) : List.of();
        } catch (DateTimeException exception) {
            throw invalidDate("endDate");
        }
        var result = new ArrayList<Occurrence>();
        for (var template : templates) {
            try {
                if (template.getReferenceType() == ReferenceType.ALWAYS) {
                    result.add(new Occurrence(template, 0, null, null, null));
                    continue;
                }
                Integer conditional = length == LengthType.LONG
                        ? template.getLongOffsetDays() : template.getShortOffsetDays();
                int offset = conditional == null ? template.getDefaultOffsetDays() : conditional;
                if (template.getReferenceType() == ReferenceType.MONTH_END) {
                    for (int index = 0; index < cycles.size(); index++) {
                        var cycle = cycles.get(index);
                        result.add(new Occurrence(template, index + 1, cycle, offset,
                                businessDays.calculate(cycle.endDate(), offset, holidays)));
                    }
                } else {
                    LocalDate reference = template.getReferenceType() == ReferenceType.COURSE_START
                            ? startDate : endDate;
                    result.add(new Occurrence(template, 0, null, offset,
                            businessDays.calculate(reference, offset, holidays)));
                }
            } catch (DateTimeException exception) {
                throw invalidDate(template.getReferenceType() == ReferenceType.COURSE_START ? "startDate" : "endDate");
            }
        }
        return List.copyOf(result);
    }

    // 날짜 계산 실패는 신규 등록과 동일한 필드 입력 오류로 반환
    private static BusinessException invalidDate(String field) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, "템플릿 마감을 계산할 수 있는 과정 날짜를 입력해 주세요.")));
    }

    public record Occurrence(
            TaskTemplate template, // 적용 템플릿
            int occurrence, // 단일·상시는 0, 월 주기는 1부터
            MonthlyCycle cycle, // 월 주기의 실제 기간, 그 외 null
            Integer offset, // 조건 우선순위로 선택한 오프셋, 상시는 null
            DeadlineResult deadline // 보정 전후·사유, 상시는 null
    ) {
    }
}

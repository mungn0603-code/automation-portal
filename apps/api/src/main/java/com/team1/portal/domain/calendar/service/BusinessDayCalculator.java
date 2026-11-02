package com.team1.portal.domain.calendar.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * 기준일과 달력일 오프셋으로 마감을 계산하고, 비영업일이면 이전 영업일로 보정
 */
public class BusinessDayCalculator {

    /**
     * 먼저 기준일에 오프셋을 더한 뒤, 계산일이 쉬는 날이면 하루씩 뒤로 이동
     *
     * @param referenceDate 기준일
     * @param offsetDays 달력일 기준 오프셋
     * @param holidays 공휴일·회사 휴무일 날짜
     * @return 보정 전후 날짜, 전체 사유, 당긴 달력 일수와 날짜별 상세 내역.
     *         보정이 없으면 사유·상세는 비어 있고 당긴 일수는 0
     */
    public DeadlineResult calculate(
            LocalDate referenceDate,
            int offsetDays,
            Set<LocalDate> holidays
    ) {
        // 원래 계산일은 화면 설명과 이력 보존에 필요하므로 불변
        LocalDate rawDueDate = referenceDate.plusDays(offsetDays);
        LocalDate dueDate = rawDueDate;

        // 요약에는 같은 사유가 한 번만 필요, 상세에는 건너뛴 모든 날짜가 필요
        Set<ShiftReason> reasons = EnumSet.noneOf(ShiftReason.class);
        List<ShiftDetail> details = new ArrayList<>();

        // 연휴 중간에서 멈출 수 있으므로 첫 영업일까지 반복
        while (true) {
            boolean weekend = dueDate.getDayOfWeek() == DayOfWeek.SATURDAY
                    || dueDate.getDayOfWeek() == DayOfWeek.SUNDAY;
            boolean holiday = holidays.contains(dueDate);

            // 최종 영업일은 건너뛴 날이 아니므로 상세 내역에 넣기 전에 종료
            if (!weekend && !holiday) {
                break;
            }

            // 날짜별 사유와 전체 요약을 함께 보존. 주말·공휴일이 겹치면 둘 다 기록.
            Set<ShiftReason> dailyReasons = EnumSet.noneOf(ShiftReason.class);
            if (weekend) {
                dailyReasons.add(ShiftReason.WEEKEND);
            }
            // 토요일이 공휴일이면 두 사유가 동시에 참
            if (holiday) {
                dailyReasons.add(ShiftReason.HOLIDAY);
            }

            // 원래 계산일부터 역순으로 쌓아 보정 경로를 그대로 설명할 수 있도록 함
            // ShiftDetail : 집합을 불변 복사(날짜별 사유가 나중에 바뀌지 않음)
            details.add(new ShiftDetail(dueDate, dailyReasons));
            reasons.addAll(dailyReasons);
            dueDate = dueDate.minusDays(1);
        }

        long shiftedDays = ChronoUnit.DAYS.between(dueDate, rawDueDate);
        return new DeadlineResult(rawDueDate, dueDate, reasons, shiftedDays, details);
    }
}

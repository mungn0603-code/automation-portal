package com.team1.portal.domain.calendar.service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

// 과정 기간을 연속된 월 주기로 나누며, 주기 경계에는 영업일 보정을 적용하지 않음
public class MonthlyCycleCalculator {

    // 다음 달 같은 날짜 전날까지 계산하고, 같은 날짜가 없으면 다음 달 말일까지 포함
    public List<MonthlyCycle> calculate(LocalDate startDate, LocalDate endDate) {
        Objects.requireNonNull(startDate, "과정 시작일은 필수");
        Objects.requireNonNull(endDate, "과정 종료일은 필수");
        if (endDate.isBefore(startDate)) {
            throw new IllegalArgumentException("과정 종료일은 시작일보다 빠를 수 없음");
        }

        // 과정 기간 내 주기 목록
        List<MonthlyCycle> cycles = new ArrayList<>();
        LocalDate cycleStart = startDate;
        while (true) {
            LocalDate cycleEnd;
            // 시작일과 종료일이 같은 달에 있다면 종료일이 주기 종료일
            if (YearMonth.from(cycleStart).equals(YearMonth.from(endDate))) {
                cycleEnd = endDate;
            } else {
                YearMonth nextMonth = YearMonth.from(cycleStart).plusMonths(1);
                cycleEnd = cycleStart.getDayOfMonth() > nextMonth.lengthOfMonth()
                        // 다음 달에 해당 일이 없으므로 다음 달의 마지막 날
                        ? nextMonth.atEndOfMonth()
                        // 다음 달 해당 일로 만든 뒤 하루 빼기
                        : nextMonth.atDay(cycleStart.getDayOfMonth()).minusDays(1);
                if (cycleEnd.isAfter(endDate)) {
                    // 주기 종료일이 과정 종료일을 넘어가지 않게 함
                    cycleEnd = endDate;
                }
            }

            // 월 주기로 만들어서 과정 기간 내 주기 목록에 추가
            cycles.add(new MonthlyCycle(cycleStart, cycleEnd));
            if (cycleEnd.equals(endDate)) {
                // 주기가 과정 종료일까지 도달했다면 주기 목록을 변경할 수 없는 목록으로 복사해서 return
                return List.copyOf(cycles);
            }
            // 말일 보정 이후에도 직전 주기 종료일 다음 날을 새 기준으로 사용
            cycleStart = cycleEnd.plusDays(1);
        }
    }
}

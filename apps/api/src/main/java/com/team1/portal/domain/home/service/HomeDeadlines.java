package com.team1.portal.domain.home.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;

public final class HomeDeadlines {
    // 홈의 영업일 계산만 제공하므로 인스턴스 생성을 막는다.
    private HomeDeadlines() {
    }

    // 오늘을 0일로 두고 주말·등록 휴일을 제외한 N번째 영업일을 반환한다.
    public static LocalDate dueSoonEnd(LocalDate today, int businessDays, Set<LocalDate> holidays) {
        LocalDate end = today;
        int days = 0;
        while (days < businessDays) {
            end = end.plusDays(1);
            if (end.getDayOfWeek() != DayOfWeek.SATURDAY
                    && end.getDayOfWeek() != DayOfWeek.SUNDAY && !holidays.contains(end)) {
                days++;
            }
        }
        return end;
    }
}

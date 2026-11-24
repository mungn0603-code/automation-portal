package com.team1.portal.domain.messenger.service;

import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.home.service.HomeDeadlines;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

@Component
public class MessengerDeadlineWindow {
    private final HolidayRepository holidays;
    private final int dueSoonBusinessDays;

    // 담당자·리더·관리자에 동일한 메신저 임박 기준을 사용한다.
    public MessengerDeadlineWindow(
            HolidayRepository holidays,
            @Value("${portal.messenger.due-soon-business-days:2}") int dueSoonBusinessDays
    ) {
        if (dueSoonBusinessDays < 0 || dueSoonBusinessDays > 30) {
            throw new IllegalArgumentException("메신저 임박 기준은 0~30영업일이어야 합니다.");
        }
        this.holidays = holidays;
        this.dueSoonBusinessDays = dueSoonBusinessDays;
    }

    // 등록 휴일과 주말을 제외한 임박 범위의 마지막 날짜를 계산한다.
    public LocalDate dueSoonEnd(LocalDate date) {
        return HomeDeadlines.dueSoonEnd(date, dueSoonBusinessDays, holidays.findHolidayDates());
    }
}

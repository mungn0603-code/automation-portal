package com.team1.portal.domain.calendar.service;

import com.team1.portal.domain.calendar.entity.Holiday;
import com.team1.portal.domain.calendar.entity.HolidaySource;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;

@Service
@Slf4j
@RequiredArgsConstructor
public class SpecialDaySyncService {
    private final HolidayRepository holidays;
    private final HolidayDeadlineService deadlines;

    // 검증이 끝난 월의 API 출처만 한 트랜잭션에서 동기화한다.
    @Transactional
    public void replaceMonth(YearMonth month, Map<LocalDate, String> incoming) {
        var beforeDates = deadlines.beginChange();
        var existing = holidays.findAllBySourceAndHolidayDateBetween(
                HolidaySource.API, month.atDay(1), month.atEndOfMonth());
        if (incoming.isEmpty() && !existing.isEmpty()) {
            log.warn("특일 API 빈 응답으로 기존 공휴일을 유지합니다: month={}, retainedCount={}",
                    month, existing.size());
            return;
        }

        var remaining = new HashMap<>(incoming);
        for (var holiday : existing) {
            var date = holiday.getHolidayDate();
            String name = remaining.remove(date);
            if (name == null) {
                holidays.delete(holiday);
            } else {
                holiday.change(date, name);
            }
        }
        remaining.forEach((date, name) -> holidays.save(new Holiday(date, name, HolidaySource.API)));
        holidays.flush();
        deadlines.apply(beforeDates);
    }
}

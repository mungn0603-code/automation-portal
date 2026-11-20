package com.team1.portal.domain.calendar.service;

import com.team1.portal.domain.calendar.entity.Holiday;
import com.team1.portal.domain.calendar.entity.HolidaySource;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class SpecialDaySyncService {
    private final HolidayRepository holidays;
    private final JdbcTemplate jdbc;

    // 검증이 끝난 월의 API 출처만 한 트랜잭션에서 동기화한다.
    @Transactional
    public void replaceMonth(YearMonth month, Map<LocalDate, String> incoming) {
        lockMonth(month);
        var remaining = new HashMap<>(incoming);
        for (var holiday : holidays.findAllBySourceAndHolidayDateBetween(
                HolidaySource.API, month.atDay(1), month.atEndOfMonth())) {
            var date = holiday.getHolidayDate();
            String name = remaining.remove(date);
            if (name == null) {
                holidays.delete(holiday);
            } else {
                holiday.change(date, name);
            }
        }
        remaining.forEach((date, name) -> holidays.save(new Holiday(date, name, HolidaySource.API)));
    }

    // 복수 인스턴스에서 동일 월을 쓰는 작업을 직렬화한다.
    private void lockMonth(YearMonth month) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var statement = connection.prepareStatement("SELECT pg_advisory_xact_lock(?, ?)")) {
                statement.setInt(1, 0x484F4C49);
                statement.setInt(2, month.getYear() * 12 + month.getMonthValue());
                statement.execute();
            }
            return null;
        });
    }
}

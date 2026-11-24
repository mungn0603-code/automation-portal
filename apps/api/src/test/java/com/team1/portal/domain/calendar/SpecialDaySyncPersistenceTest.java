package com.team1.portal.domain.calendar;

import com.team1.portal.domain.calendar.dto.CreateHolidayRequest;
import com.team1.portal.domain.calendar.dto.HolidayQuery;
import com.team1.portal.domain.calendar.dto.HolidayResponse;
import com.team1.portal.domain.calendar.entity.HolidaySource;
import org.junit.jupiter.api.Test;

import java.time.YearMonth;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SpecialDaySyncPersistenceTest extends HolidayPersistenceSupport {
    // 빈 월 응답이 와도 기존 API 공휴일과 보정된 마감·버전을 유지한다.
    @Test
    void emptyMonthKeepsStoredApiHolidayAndAdjustedDeadline() {
        var task = persistTask(course, "TODO");
        var month = YearMonth.from(RAW_DATE);

        sync.replaceMonth(month, Map.of(RAW_DATE, "공휴일"));
        var saved = holidays.list(admin, new HolidayQuery(RAW_DATE, RAW_DATE, 0, 20)).items();
        assertThat(saved).extracting(HolidayResponse::source).containsExactly(HolidaySource.API);

        var before = reload(task);
        assertThat(before.getDueDate()).isBefore(RAW_DATE);
        sync.replaceMonth(month, Map.of());

        assertThat(holidays.list(admin, new HolidayQuery(RAW_DATE, RAW_DATE, 0, 20)).items())
                .containsExactlyElementsOf(saved);
        var after = reload(task);
        assertThat(after.getDueDate()).isEqualTo(before.getDueDate());
        assertThat(after.getDeadlineAdjustment()).isEqualTo(before.getDeadlineAdjustment());
        assertThat(after.getVersion()).isEqualTo(before.getVersion());
    }

    // API 출처가 지워져도 같은 일자의 회사 휴무와 업무 보정이 유지된다.
    @Test
    void removingApiHolidayKeepsDeadlineWhenManualHolidayRemains() {
        var task = persistTask(course, "TODO");
        var saved = holidays.create(admin, new CreateHolidayRequest(RAW_DATE, "회사 휴무일"));
        var before = reload(task);
        var month = YearMonth.from(RAW_DATE);

        sync.replaceMonth(month, Map.of(RAW_DATE, "공휴일"));
        assertThat(holidays.list(admin, new HolidayQuery(RAW_DATE, RAW_DATE, 0, 20)).items())
                .extracting(HolidayResponse::source)
                .containsExactly(HolidaySource.API, HolidaySource.MANUAL);
        sync.replaceMonth(month, Map.of(RAW_DATE.plusDays(1), "다른 공휴일"));

        assertThat(holidays.list(admin, new HolidayQuery(RAW_DATE, RAW_DATE, 0, 20)).items())
                .containsExactly(saved.holiday());
        var after = reload(task);
        assertThat(after.getDeadlineAdjustment()).isEqualTo(before.getDeadlineAdjustment());
        assertThat(after.getVersion()).isEqualTo(before.getVersion());
    }
}

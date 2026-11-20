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
        sync.replaceMonth(month, Map.of());

        assertThat(holidays.list(admin, new HolidayQuery(RAW_DATE, RAW_DATE, 0, 20)).items())
                .containsExactly(saved.holiday());
        var after = reload(task);
        assertThat(after.getDeadlineAdjustment()).isEqualTo(before.getDeadlineAdjustment());
        assertThat(after.getVersion()).isEqualTo(before.getVersion());
    }
}

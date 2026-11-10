package com.team1.portal.acceptance.common.calendar;

import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.calendar.service.ShiftDetail;
import com.team1.portal.domain.calendar.service.ShiftReason;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CommonBusinessDayCalculatorTest {

    private final BusinessDayCalculator calculator = new BusinessDayCalculator();

    // 공통 테스트 세트 기준 공휴일 세트
    private static final Set<LocalDate> HOLIDAYS = Set.of(
            LocalDate.of(2026, 10, 3),
            LocalDate.of(2026, 10, 5),
            LocalDate.of(2026, 10, 9),
            LocalDate.of(2026, 12, 25),
            LocalDate.of(2027, 1, 1)
    );

    // R01: 오프셋이 0이고 기준일이 영업일이면 날짜 유지
    // | R01 | 2026-10-14 | 0 | 2026-10-14 | 2026-10-14 | 없음 |
    @Test
    void R01_offset_zero_on_business_day() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 10, 14),
                0,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2026, 10, 14), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 10, 14), result.dueDate());
        assertEquals(Set.of(), result.shiftReasons());
        assertEquals(0L, result.shiftedDays());
        assertEquals(List.of(), result.shiftDetails());
    }

    // R02: 음수 오프셋으로 계산한 날짜가 토요일이면 금요일로 당김
    // | R02 | 2026-10-20 | -3 | 2026-10-17 | 2026-10-16 | 토요일 |
    @Test
    void R02_negative_offset_lands_on_saturday() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 10, 20),
                -3,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2026, 10, 17), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 10, 16), result.dueDate());
        assertEquals(Set.of(ShiftReason.WEEKEND), result.shiftReasons());
        assertEquals(1L, result.shiftedDays());
        assertEquals(List.of(
                new ShiftDetail(LocalDate.of(2026, 10, 17), Set.of(ShiftReason.WEEKEND))
        ), result.shiftDetails());
    }

    // R03: 공휴일과 주말이 이어지면 첫 영업일까지 계속 당김
    // | R03 | 2026-10-12 | -7 | 2026-10-05 | 2026-10-02 | 공휴일, 이어서 주말과 공휴일 |
    @Test
    void R03_holiday_followed_by_consecutive_non_business_days() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 10, 12),
                -7,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2026, 10, 5), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 10, 2), result.dueDate());
        assertEquals(Set.of(ShiftReason.WEEKEND, ShiftReason.HOLIDAY), result.shiftReasons());
        assertEquals(3L, result.shiftedDays());
        assertEquals(List.of(
                new ShiftDetail(LocalDate.of(2026, 10, 5), Set.of(ShiftReason.HOLIDAY)),
                new ShiftDetail(LocalDate.of(2026, 10, 4), Set.of(ShiftReason.WEEKEND)),
                new ShiftDetail(LocalDate.of(2026, 10, 3), Set.of(ShiftReason.WEEKEND, ShiftReason.HOLIDAY))
        ), result.shiftDetails());
    }

    // R04: 계산일이 공휴일이면 전 영업일로 당김
    // | R04 | 2026-10-16 | -7 | 2026-10-09 | 2026-10-08 | 공휴일 |
    @Test
    void R04_offset_lands_on_holiday() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 10, 16),
                -7,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2026, 10, 9), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 10, 8), result.dueDate());
        assertEquals(Set.of(ShiftReason.HOLIDAY), result.shiftReasons());
        assertEquals(1L, result.shiftedDays());
        assertEquals(List.of(
                new ShiftDetail(LocalDate.of(2026, 10, 9), Set.of(ShiftReason.HOLIDAY))
        ), result.shiftDetails());
    }

    // R05: 계산일이 토요일이면서 공휴일이어도 전 영업일로 당김
    // | R05 | 2026-10-03 | 0 | 2026-10-03 | 2026-10-02 | 공휴일(토요일) |
    @Test
    void R05_holiday_overlaps_with_saturday() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 10, 3),
                0,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2026, 10, 3), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 10, 2), result.dueDate());
        assertEquals(Set.of(ShiftReason.WEEKEND, ShiftReason.HOLIDAY), result.shiftReasons());
        assertEquals(1L, result.shiftedDays());
        assertEquals(List.of(
                new ShiftDetail(LocalDate.of(2026, 10, 3), Set.of(ShiftReason.WEEKEND, ShiftReason.HOLIDAY))
        ), result.shiftDetails());
    }

    // R06: 큰 음수 오프셋으로 계산해도 영업일이면 날짜 유지
    // | R06 | 2026-11-30 | -28 | 2026-11-02 | 2026-11-02 | 없음 |
    @Test
    void R06_negative_offset_lands_on_business_day() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 11, 30),
                -28,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2026, 11, 2), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 11, 2), result.dueDate());
        assertEquals(Set.of(), result.shiftReasons());
        assertEquals(0L, result.shiftedDays());
        assertEquals(List.of(), result.shiftDetails());
    }

    // R07: 양수 오프셋으로 다음 달 일요일에 도달하면 금요일로 당김
    // | R07 | 2026-11-30 | 6 | 2026-12-06 | 2026-12-04 | 일요일 |
    @Test
    void R07_positive_offset_lands_on_sunday() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 11, 30),
                6,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2026, 12, 6), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 12, 4), result.dueDate());
        assertEquals(Set.of(ShiftReason.WEEKEND), result.shiftReasons());
        assertEquals(2L, result.shiftedDays());
        assertEquals(List.of(
                new ShiftDetail(LocalDate.of(2026, 12, 6), Set.of(ShiftReason.WEEKEND)),
                new ShiftDetail(LocalDate.of(2026, 12, 5), Set.of(ShiftReason.WEEKEND))
        ), result.shiftDetails());
    }

    // R08: 계산일이 성탄절이면 전 영업일로 당김
    // | R08 | 2026-12-24 | 1 | 2026-12-25 | 2026-12-24 | 공휴일 |
    @Test
    void R08_christmas_holiday() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 12, 24),
                1,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2026, 12, 25), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 12, 24), result.dueDate());
        assertEquals(Set.of(ShiftReason.HOLIDAY), result.shiftReasons());
        assertEquals(1L, result.shiftedDays());
        assertEquals(List.of(
                new ShiftDetail(LocalDate.of(2026, 12, 25), Set.of(ShiftReason.HOLIDAY))
        ), result.shiftDetails());
    }

    // R09: 계산일이 새해 공휴일이면 이전 해의 전 영업일로 당김
    // | R09 | 2026-12-31 | 1 | 2027-01-01 | 2026-12-31 | 공휴일 (해가 바뀌어도 전 영업일) |
    @Test
    void R09_new_year_holiday_shifts_to_previous_year() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 12, 31),
                1,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2027, 1, 1), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 12, 31), result.dueDate());
        assertEquals(Set.of(ShiftReason.HOLIDAY), result.shiftReasons());
        assertEquals(1L, result.shiftedDays());
        assertEquals(List.of(
                new ShiftDetail(LocalDate.of(2027, 1, 1), Set.of(ShiftReason.HOLIDAY))
        ), result.shiftDetails());
    }

    // R10: 연말이라도 계산일이 영업일이면 날짜 유지
    // | R10 | 2026-12-21 | 10 | 2026-12-31 | 2026-12-31 | 없음 |
    @Test
    void R10_year_end_business_day_is_unchanged() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 12, 21),
                10,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2026, 12, 31), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 12, 31), result.dueDate());
        assertEquals(Set.of(), result.shiftReasons());
        assertEquals(0L, result.shiftedDays());
        assertEquals(List.of(), result.shiftDetails());
    }

    // R11: 큰 양수 오프셋으로 해를 넘긴 뒤 일요일이면 금요일로 당김
    // | R11 | 2026-11-27 | 212 | 2027-06-27 | 2027-06-25 | 일요일 |
    @Test
    void R11_large_offset_crosses_year() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 11, 27),
                212,
                HOLIDAYS
        );

        assertEquals(LocalDate.of(2027, 6, 27), result.rawDueDate());
        assertEquals(LocalDate.of(2027, 6, 25), result.dueDate());
        assertEquals(Set.of(ShiftReason.WEEKEND), result.shiftReasons());
        assertEquals(2L, result.shiftedDays());
        assertEquals(List.of(
                new ShiftDetail(LocalDate.of(2027, 6, 27), Set.of(ShiftReason.WEEKEND)),
                new ShiftDetail(LocalDate.of(2027, 6, 26), Set.of(ShiftReason.WEEKEND))
        ), result.shiftDetails());
    }
}

package com.team1.portal.acceptance.custom.calendar;

import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.calendar.service.ShiftDetail;
import com.team1.portal.domain.calendar.service.ShiftReason;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CustomBusinessDayCalculatorTest {

    private final BusinessDayCalculator calculator = new BusinessDayCalculator();

    // T001: 긴 연휴와 주말이 이어져도 첫 영업일까지 모든 보정 날짜와 사유를 보존
    // 연휴가 길게 이어질 때(계산일이 공휴일이고 그 전날들도 주말 및 공휴일로 이어짐) - 쉬는 날이 아닌 첫 영업일까지 계속 당김, 당긴 사유 표시
    @Test
    void T001_long_holiday_sequence() {
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2027, 2, 10),
                0,
                Set.of(
                        LocalDate.of(2027, 2, 5),
                        LocalDate.of(2027, 2, 8),
                        LocalDate.of(2027, 2, 9),
                        LocalDate.of(2027, 2, 10)
                )
        );

        assertEquals(LocalDate.of(2027, 2, 10), result.rawDueDate());
        assertEquals(LocalDate.of(2027, 2, 4), result.dueDate());
        assertEquals(6L, result.shiftedDays());
        assertEquals(Set.of(ShiftReason.WEEKEND, ShiftReason.HOLIDAY), result.shiftReasons());
        assertEquals(List.of(
                new ShiftDetail(LocalDate.of(2027, 2, 10), Set.of(ShiftReason.HOLIDAY)),
                new ShiftDetail(LocalDate.of(2027, 2, 9), Set.of(ShiftReason.HOLIDAY)),
                new ShiftDetail(LocalDate.of(2027, 2, 8), Set.of(ShiftReason.HOLIDAY)),
                new ShiftDetail(LocalDate.of(2027, 2, 7), Set.of(ShiftReason.WEEKEND)),
                new ShiftDetail(LocalDate.of(2027, 2, 6), Set.of(ShiftReason.WEEKEND)),
                new ShiftDetail(LocalDate.of(2027, 2, 5), Set.of(ShiftReason.HOLIDAY))
        ), result.shiftDetails());
    }

    // T002: 음수 오프셋으로 과정 시작일 이전이 되어도 계산기에서 시작일로 제한하지 않음
    // 오프셋이 음수라 계산일이 과정 시작일보다 앞섬 - 계산 규칙대로 마감 계산 (과정 시작 전 마감도 허용되는지 운영 측 확인 필요)
    @Test
    void T002_deadline_before_course_start() {
        LocalDate courseStart = LocalDate.of(2026, 10, 20);
        DeadlineResult result = calculator.calculate(courseStart, -7, Set.of());

        assertEquals(LocalDate.of(2026, 10, 13), result.rawDueDate());
        assertEquals(LocalDate.of(2026, 10, 13), result.dueDate());
        assertEquals(Set.of(), result.shiftReasons());
        assertEquals(0L, result.shiftedDays());
        assertEquals(List.of(), result.shiftDetails());
    }

    // T003: 회사 휴무일도 전달받은 휴일 목록에 포함하면 HOLIDAY 사유로 전 영업일까지 보정
    // 회사 휴무일을 수동으로 추가한 날이 계산일 - 공휴일과 같게 전 영업일로 당김, 사유에 회사 휴무일 표시
    @Test
    void T003_company_day_off() {
        LocalDate companyDayOff = LocalDate.of(2026, 11, 18);
        DeadlineResult result = calculator.calculate(
                LocalDate.of(2026, 11, 17), 1, Set.of(companyDayOff)
        );

        assertEquals(companyDayOff, result.rawDueDate());
        assertEquals(LocalDate.of(2026, 11, 17), result.dueDate());
        assertEquals(Set.of(ShiftReason.HOLIDAY), result.shiftReasons());
        assertEquals(1L, result.shiftedDays());
        assertEquals(List.of(new ShiftDetail(companyDayOff, Set.of(ShiftReason.HOLIDAY))),
                result.shiftDetails());
    }

    // T005: 서버 시간대와 관계없이 입력받은 날짜에 달력일 오프셋을 적용해 연도 경계도 유지
    // 모든 날짜 및 시각을 KST로 처리 (서버가 UTC여도 마감일이 하루 밀리지 않음) - 마감일이 기준일 + 오프셋과 일치
    @Test
    void T005_calendar_date_across_year_boundary() {
        DeadlineResult result = calculator.calculate(LocalDate.of(2026, 12, 31), 5, Set.of());

        assertEquals(LocalDate.of(2027, 1, 5), result.rawDueDate());
        assertEquals(LocalDate.of(2027, 1, 5), result.dueDate());
        assertEquals(Set.of(), result.shiftReasons());
        assertEquals(0L, result.shiftedDays());
        assertEquals(List.of(), result.shiftDetails());
    }
}
